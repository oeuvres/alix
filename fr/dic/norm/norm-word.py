#!/usr/bin/env python3
"""Apply ordered French morphological rules to a forms-only corpus frequency TSV.

The TSV defines rule priority. Keep inflectional variants together in blocks,
separated by blank lines; blocks are normally ordered by base suffix length.
Exact protection rules always take precedence.

With --reviewed, output only new proposals; do not reconsider reviewed forms or
replace their chosen heads. --seen accepts earlier review files, including rows
removed from the merged review. No Démonette lookup is required.
"""
import argparse
import csv
from collections import Counter, defaultdict

COLUMNS = 'form head form_freq head_freq rule families construction ratio form_pos family_freq risk'.split()


def pos(value):
    for category in ('VERB', 'ADV', 'ADJ', 'NOUN', 'PROPN'):
        if value.startswith(category):
            return category
    return value


def categories(value):
    return {pos(p.rstrip('?')) for p in value.split(';') if p}


def read_words(path):
    forms, lemmas, entries = defaultdict(set), defaultdict(set), defaultdict(list)
    with open(path, encoding='utf-8-sig', newline='') as stream:
        for row in csv.DictReader(stream):
            form, tag, lemma = (row[k] for k in ('INFLECTED', 'POS', 'LEMMA'))
            category = pos(tag)
            forms[form].add(category)
            if form == lemma:
                lemmas[form].add(category)
            try:
                freq = float(row['FREQLIVRES'])
            except (ValueError, TypeError):
                freq = None
            entries[form].append((tag, category, lemma, freq))
    return forms, lemmas, entries


def read_review(path):
    accepted, rejected = {}, set()
    with open(path, encoding='utf-8-sig', newline='') as stream:
        for row in csv.reader(stream, delimiter='\t'):
            if len(row) < 2 or row[0] == 'form':
                continue
            if row[0].startswith('#'):
                rejected.add(row[0][1:].strip())
            else:
                accepted[row[0]] = row[1]
    return accepted, rejected


def read_rules(path):
    with open(path, encoding='utf-8-sig', newline='') as stream:
        rules = list(csv.DictReader(stream, delimiter='\t'))
    # Preserve the configured block order. DictReader skips blank lines.
    # Sorting by individual suffix length would separate gender/number variants.
    exact, suffixes = defaultdict(list), defaultdict(list)
    for rank, rule in enumerate(rules):
        rule['src'] = categories(rule['source_pos'])
        rule['dst'] = categories(rule['target_pos'])
        target = exact if rule['stem_ends'] == '^' else suffixes
        target[rule['remove']].append((rank, rule))
    return exact, suffixes


def compatible(word, expected, dictionary):
    return word not in dictionary or bool(dictionary[word] & expected)


def adjective_heads(word, entries):
    # -ment attaches to an adjectival surface form, often feminine.
    result = {lemma for _, p, lemma, _ in entries.get(word, ()) if p == 'ADJ'}
    return result or {word}


def participles(form, entries):
    rows = entries.get(form, ())
    candidates = [(lemma, freq or 0) for tag, _, lemma, freq in rows
                  if tag.startswith('VERBpart') and lemma != form]
    if not candidates:
        return []
    verb_freq = max(freq for _, freq in candidates)
    nouns = [freq for _, p, lemma, freq in rows if p == 'NOUN' and lemma == form]
    if any(n is None or n == 0 or n >= 1 or n >= 0.1 * verb_freq for n in nouns):
        return []
    return sorted({lemma for lemma, _ in candidates})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('frequencies', help='TSV with term and occs columns')
    parser.add_argument('words', help='word.csv')
    parser.add_argument('rules', help='ordered rules TSV')
    parser.add_argument('output', help='output normalization TSV')
    parser.add_argument('--reviewed', help='merged reviewed normalization TSV')
    parser.add_argument('--seen', action='append', default=[], help='prior review TSV; repeat as needed')
    args = parser.parse_args()
    with open(args.frequencies, encoding='utf-8-sig', newline='') as stream:
        frequencies = {r['term']: int(r['occs']) for r in csv.DictReader(stream, delimiter='\t')}
    forms, lemmas, entries = read_words(args.words)
    exact, suffixes = read_rules(args.rules)
    lengths = sorted({len(s) for s in suffixes}, reverse=True)
    accepted, rejected = read_review(args.reviewed) if args.reviewed else ({}, set())
    seen = set(accepted) | rejected
    for path in args.seen:
        a, r = read_review(path)
        seen.update(a)
        seen.update(r)
    fixed_heads = set(accepted.values())
    mapped = set(accepted)
    output = []

    def eligible(head, form):
        return (head not in mapped and head != form
                and frequencies.get(head, 0) > frequencies[form])

    def add(form, head, rule, stem, flags):
        if stem is not None and len(stem) < 4:
            flags.append('short_stem')
        if form not in forms:
            flags.append('unknown_form')
        if head not in forms:
            flags.append('unknown_head')
        output.append(dict(zip(COLUMNS, [form, head, frequencies[form], frequencies[head],
            rule['remove'] + ' → ' + (rule['append'] or '∅') if rule else 'lemma',
            rule['families'] if rule else '', rule['construction'] if rule else 'inflection',
            round(frequencies[head] / frequencies[form], 3), ';'.join(sorted(forms.get(form, ()))),
            0, ';'.join(flags)])))
        mapped.add(form)

    # Descending frequency: more frequent potential heads are settled first.
    # Never choose a head that is itself a replacement source.
    for form in sorted(frequencies, key=lambda w: (-frequencies[w], w)):
        if not form.isalpha() or not form.islower() or form in seen or form in fixed_heads:
            continue
        exact_rules = exact.get(form, ())
        if any(r['remove'] == r['append'] for _, r in exact_rules):
            continue
        inflected = [h for h in participles(form, entries) if eligible(h, form)]
        if inflected:
            add(form, max(inflected, key=lambda h: (frequencies[h], h)), None, None, [])
            continue
        candidates = list(exact_rules)
        for size in lengths:
            if size < len(form):
                candidates.extend(suffixes.get(form[-size:] if size else '', ()))
        for _, rule in sorted(candidates, key=lambda item: item[0]):
            suffix = rule['remove']
            stem = form[:-len(suffix)] if suffix else form
            if rule['stem_ends'] == '^':
                if stem:
                    continue
            elif not stem or (rule['stem_ends'] != '*' and stem[-1] not in rule['stem_ends']):
                continue
            if not compatible(form, rule['src'], forms):
                continue
            if form not in forms and (len(stem) < 4 or len(suffix) < 3):
                continue
            target = stem + rule['append']
            heads = adjective_heads(target, entries) if rule['src'] == {'ADV'} and rule['dst'] == {'ADJ'} else {target}
            for head in sorted(heads, key=lambda h: (-frequencies.get(h, 0), h)):
                if not eligible(head, form) or not compatible(head, rule['dst'], forms):
                    continue
                if head in forms and not (lemmas.get(head, set()) & rule['dst']):
                    continue
                if head not in forms and (len(stem) < 4 or len(suffix) < 3):
                    continue
                shared = lemmas.get(form, set()) & lemmas.get(head, set())
                # Explicit same-POS permission in the rule overrides default protection.
                if shared and not (shared & rule['src'] & rule['dst']):
                    continue
                add(form, head, rule, stem, ['shared_lemma_pos'] if shared else [])
                break
            else:
                continue
            break
    # Group only independently observed source forms by dictionary lemma and head.
    def family(row):
        form = row['form']
        choices = {lemma for _, _, lemma, _ in entries.get(form, ())}
        return (min(choices) if len(choices) == 1 else form, row['head'])
    totals = Counter()
    for row in output:
        totals[family(row)] += row['form_freq']
    for row in output:
        row['family_freq'] = totals[family(row)]
    output.sort(key=lambda r: (r['form_freq'], r['form']))
    with open(args.output, 'w', encoding='utf-8', newline='') as stream:
        writer = csv.DictWriter(stream, fieldnames=COLUMNS, delimiter='\t', lineterminator='\n')
        writer.writeheader()
        writer.writerows(output)
    print(f'{len(frequencies):,} corpus forms; {len(output):,} proposals')


if __name__ == '__main__':
    main()
