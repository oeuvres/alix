#!/usr/bin/env python3
"""Generate a reviewable common-word → PROPN normalization TSV.

Python 3.9+; standard library only.
Usage: python norm-propn.py rules.tsv corpus-terms.tsv norm-propn-corpus.tsv
Optional --demonette ARCHIVE and --words CSV enable ordinary ancestry checks;
proper-name candidates are always generated exclusively from rules and corpus.
"""
import argparse
import csv
import io
import sys
import unicodedata
import zipfile
from collections import Counter, defaultdict
from pathlib import Path


def nfc(s):
    return unicodedata.normalize('NFC', s)


def read_tsv(path, required):
    with open(path, encoding='utf-8-sig', newline='') as f:
        reader = csv.DictReader(f, delimiter='\t')
        if not set(required) <= set(reader.fieldnames or ()):
            raise ValueError(f'{path}: expected columns {", ".join(required)}')
        yield from reader


def load_counts(path):
    counts = defaultdict(Counter)
    for r in read_tsv(path, ('term', 'upos', 'occs')):
        pos = r['upos'].strip().upper()
        if pos.startswith('PROPN'):
            pos = 'PROPN'
        elif pos.startswith('VERB'):
            pos = 'VERB'
        n = int(r['occs'])
        if n < 0:
            raise ValueError(f'{path}: negative occurrence count')
        counts[nfc(r['term'])][pos] += n
    return counts


def inflections(suffix, categories):
    """Expand regular surface variants of a rule; not independent rules."""
    adj = 'Adj' in categories
    noun = bool({'Nm', 'Nf', 'N'} & categories)
    result = {suffix}
    if (adj or noun) and not suffix.endswith(('s', 'x', 'z')):
        result.add(suffix + 's')
    if adj:
        if suffix.endswith(('ien', 'éen', 'yen', 'ïen', 'en', 'on')):
            feminine = suffix + 'ne'
        elif suffix.endswith('er'):
            feminine = suffix[:-2] + 'ère'
        elif suffix.endswith('eur'):
            feminine = suffix[:-3] + 'euse'
        elif suffix.endswith('if'):
            feminine = suffix[:-2] + 'ive'
        elif suffix.endswith('et'):
            feminine = suffix + 'te'
        elif suffix.endswith('e'):
            feminine = suffix
        else:
            feminine = suffix + 'e'
        result.update((feminine, feminine + 's'))
        if suffix.endswith('al'):
            result.add(suffix[:-2] + 'aux')
    return result


def load_rules(path):
    """Index rule expansions by suffix. The original rule order is irrelevant."""
    index = defaultdict(set)
    for r in read_tsv(path, ('remove', 'append', 'stem_ends', 'families',
                             'construction', 'source_pos')):
        remove, append = (nfc(r[k].strip().lower()) for k in ('remove', 'append'))
        context = nfc(r['stem_ends'].strip().lower()) or '*'
        if not remove or not remove.isalpha() or (append and not append.isalpha()):
            raise ValueError(f'{path}: invalid suffix transformation {remove!r} → {append!r}')
        if context != '*' and not context.isalpha():
            raise ValueError(f'{path}: invalid stem_ends {context!r}')
        families = int(r['families'])
        if families < 1:
            raise ValueError(f'{path}: families must be positive')
        categories = set(r['source_pos'].split(','))
        for suffix in inflections(remove, categories):
            index[suffix].add((remove, append, context, families, r['construction']))
    return index


def load_ordinary(archive, words):
    """Optional negative evidence: ordinary ancestry only, never name pairs."""
    ancestors = defaultdict(set)
    lemmas = defaultdict(set)
    if words:
        with open(words, encoding='utf-8-sig', newline='') as f:
            for r in csv.DictReader(f):
                w, lemma = (nfc(r[k]) for k in ('INFLECTED', 'LEMMA'))
                if w.islower() and lemma.islower() and r['POS'] in {'ADJ', 'NOUN', 'VERB', 'ADV'}:
                    lemmas[w].add(lemma)
    if archive:
        with zipfile.ZipFile(archive) as z, io.TextIOWrapper(z.open('relations.csv'), encoding='utf-8-sig', newline='') as f:
            for r in csv.DictReader(f, delimiter='\t'):
                if r['orientation'] != 'des2as' or r['complexite'] != 'simple':
                    continue
                if r['cat_2'] not in {'Adj', 'Nm', 'Nf', 'N', 'V', 'Adv', 'Num'}:
                    continue
                w, b = nfc(r['graph_1']), nfc(r['graph_2'])
                if w.islower() and b.islower() and w.isalpha() and b.isalpha() and w != b:
                    ancestors[w].add(b)
    return ancestors, lemmas


def generate(counts, rules, args):
    totals = {w: sum(c.values()) for w, c in counts.items()}
    heads = defaultdict(list)
    for w, c in counts.items():
        if (w.isalpha() and w[0].isupper() and c['PROPN'] >= args.min_head
                and c['PROPN'] >= args.min_share * totals[w]):
            heads[w.lower()].append(w)
    max_suffix = max(map(len, rules), default=0)
    matches = defaultdict(dict)
    groups = defaultdict(set)
    ordinary_guesses = defaultdict(set)
    for w, c in counts.items():
        if (not w.isalpha() or not w.islower() or c['PROPN'] >= totals[w] * .5
                or c['X'] >= totals[w] * .5):
            continue
        for n in range(1, min(len(w), max_suffix) + 1):
            suffix, stem = w[-n:], w[:-n]
            for remove, append, context, support, construction in rules.get(suffix, ()):
                # Whole-form exception, e.g. cartésien → descartes, uses the
                # same representation. No general prefix or accent folding.
                if not stem:
                    if context != '*' or not append or len(remove) < 6:
                        continue
                elif context != '*' and stem[-1] not in context:
                    continue
                if len(stem) == 1 and (context == '*' or len(remove) < 5):
                    continue
                target = stem + append
                if target == w or len(target) < 3:
                    continue
                # Three-letter names are possible (Mao); require a substantial suffix.
                if len(target) == 3 and len(remove) < 3:
                    continue
                if target in totals and target.islower():
                    ordinary_guesses[w].add((target, suffix, support))
                for head in heads.get(target, ()):
                    # Group variants of the same derivational lemma for frequency protection.
                    lemma = stem + remove
                    groups[head, lemma].add(w)
                    hit = (support, len(remove), suffix, append, construction, lemma)
                    old = matches[w].get(head)
                    if old is None or hit > old:
                        matches[w][head] = hit
    ancestors, lemmas = load_ordinary(args.demonette, args.words)
    for w, candidates in matches.items():
        wf = totals[w]
        eligible = []
        for head, (support, _, suffix, append, construction, lemma) in candidates.items():
            hf = counts[head]['PROPN']
            family_freq = sum(totals[v] for v in groups[head, lemma])
            if hf < args.min_ratio * max(wf, family_freq):
                continue
            # Direct ordinary ancestry outweighs an inferred name relationship.
            # Inflections and other derivatives of the SAME head are not rivals.
            bases = {w, lemma} | lemmas.get(w, set())
            direct = set().union(*(ancestors.get(x, set()) for x in bases))
            # Do not mistake a sibling derivative for an independent ancestor.
            if any(b not in bases and b != head.lower()
                   and head not in matches.get(b, {}) for b in direct):
                continue
            # A competing ordinary noun from the same suffix, supported by
            # more families and at least as frequent as the proposed name.
            # This is deliberately weaker evidence than documented ancestry.
            if any(b not in bases and head not in matches.get(b, {})
                   and b not in {head.lower(), head.lower().removesuffix('s')}
                   and ending == suffix and evidence > support
                   and counts[b]['NOUN'] >= .5 * totals[b]
                   and totals[b] >= max(hf, 5)
                   for b, ending, evidence in ordinary_guesses[w]):
                continue
            # A frequent lowercase spelling of the proposed name is evidence
            # of a common-word head, not an absolute dictionary exclusion.
            if totals.get(head.lower(), 0) >= max(5, hf):
                continue
            eligible.append((hf, support, head, suffix, append, construction, family_freq))
        if not eligible:
            continue
        # Frequency decides between distinct heads. Support breaks ties only.
        hf, support, head, suffix, append, construction, family_freq = min(
            eligible, key=lambda x: (-x[0], -x[1], x[2]))
        dist = ';'.join(f'{p}:{n}' for p, n in sorted(counts[w].items(), key=lambda x: (-x[1], x[0])))
        yield (w, head, wf, hf, f'{suffix} → {append or "∅"}', support,
               construction, round(hf / wf, 3), dist, family_freq)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('rules', type=Path)
    parser.add_argument('freqlist', type=Path)
    parser.add_argument('output', type=Path)
    parser.add_argument('--min-head', type=int, default=5)
    parser.add_argument('--min-ratio', type=float, default=.5)
    parser.add_argument('--min-share', type=float, default=.5)
    parser.add_argument('--demonette', type=Path, help='optional ordinary-ancestor evidence archive')
    parser.add_argument('--words', type=Path, help='optional word.csv for ordinary lemma evidence')
    args = parser.parse_args()
    if args.min_head < 1 or args.min_ratio < 0 or not 0 <= args.min_share <= 1:
        parser.error('invalid frequency thresholds')
    result = sorted(generate(load_counts(args.freqlist), load_rules(args.rules), args),
                    key=lambda r: (r[2], r[0]))
    with open(args.output, 'w', encoding='utf-8', newline='') as f:
        writer = csv.writer(f, delimiter='\t', lineterminator='\n')
        writer.writerow(('form', 'head', 'form_freq', 'head_freq', 'rule', 'families',
                         'construction', 'ratio', 'form_pos', 'family_freq'))
        writer.writerows(result)
    print(f'{len(result)} candidate replacements: {args.output}', file=sys.stderr)


if __name__ == '__main__':
    main()
