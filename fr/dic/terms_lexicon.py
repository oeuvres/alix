#!/usr/bin/env python3
"""Classify a term-frequency list against a French lexicon.

A term is tested as indexed by Alix (lemma, possibly suffixed _PRON or similar):
  marker    analyzer marker such as [PUNCT] or {REF}
  word      inflection or lemma of the lexicon, as is, or lowercased when only
            the first of several letters is a capital
  compound  form whose hyphen- or apostrophe-joined parts are words
            (connaissance-copie, d'ensemble, qu'est-ce)
  mwe       space-separated form whose every part is a word, an elided part
            such as l' or d' being tested with its apostrophe (à la manière de)
  unknown   anything else
An empty hyphen part (inter-, non-) makes the term unknown. Writes the input
rows with a status column, and prints types and tokens by status.

Usage: terms_lexicon.py clean-lexicon.csv terms.tsv out.tsv
"""

import csv
import re
import sys
import unicodedata


def classify(term, words):
    """Return the status of one term.
    @param term indexed term
    @param words set of known forms
    @return marker, word, compound, mwe or unknown
    """
    if term.startswith("[") or term.startswith("{"):
        return "marker"
    term = unicodedata.normalize("NFC", re.sub(r"_[A-Z]+$", "", term)).replace("’", "'")
    if known(term, words):
        return "word"
    if " " in term:
        return "mwe" if all(part_known(p, words) for p in term.split(" ")) else "unknown"
    if ("-" in term or "'" in term) and part_known(term, words):
        return "compound"
    return "unknown"


def known(form, words):
    """Test a form as is, and lowercased when it is capitalized only on its first
    letter (sentence start, title). An all-capitals form (AB, BA) and a single capital
    (A: à, avoir or a variable) must match exactly.
    @param form candidate form
    @param words set of known forms
    @return true if the lexicon has it
    """
    if form in words:
        return True
    return (len(form) > 1 and form[0].isupper() and form[1:] == form[1:].lower()
            and form.lower() in words)


def load(path):
    """Load inflections and lemmas of a cleaned lexicon.
    @param path csv with inflection,upos,lemma
    @return set of known forms
    """
    words = set()
    with open(path, encoding="utf-8", newline="") as f:
        for row in csv.DictReader(f):
            for key in ("inflection", "lemma"):
                if row[key]:
                    words.add(row[key].replace("’", "'"))
    return words


def main(argv):
    """Classify the terms and write the annotated list.
    @param argv lexicon csv, terms tsv, output tsv
    @return process exit status
    """
    if len(argv) != 3:
        print(__doc__, file=sys.stderr)
        return 1
    words = load(argv[0])
    stats = {}
    with open(argv[1], encoding="utf-8") as src, open(argv[2], "w", encoding="utf-8") as out:
        header = src.readline().rstrip("\n")
        out.write(header + "\tstatus\n")
        for line in src:
            cells = line.rstrip("\n").split("\t")
            status = classify(cells[0], words)
            occs = int(cells[1]) if len(cells) > 1 and cells[1].isdigit() else 0
            types, tokens = stats.get(status, (0, 0))
            stats[status] = (types + 1, tokens + occs)
            out.write("\t".join(cells) + "\t" + status + "\n")
    total = sum(t for _, t in stats.values()) or 1
    print(f"{'status':10}{'types':>9}{'tokens':>12}{'tok%':>8}", file=sys.stderr)
    for status, (types, tokens) in sorted(stats.items(), key=lambda x: -x[1][1]):
        print(f"{status:10}{types:9}{tokens:12}{100 * tokens / total:8.2f}", file=sys.stderr)
    return 0


def part_known(part, words):
    """Test one part of an expression: a word, words joined by hyphens, or an
    elided word followed by a part (d'ensemble, qu'est-ce).
    @param part space-separated part, or a whole term without space
    @param words set of known forms
    @return true if the part is made of words
    """
    if not part:
        return False
    if known(part, words):
        return True
    i = part.find("'")
    if 0 < i < len(part) - 1:
        elided = known(part[:i + 1], words) or known(part[:i], words)
        return elided and part_known(part[i + 1:], words)
    if "-" in part:
        return all(part_known(p, words) for p in part.split("-"))
    return False


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
