#!/usr/bin/env python3
"""Classify lowercase corpus terms absent from Morphalou (standard library only)."""
import argparse
import csv
import re
import unicodedata
from collections import Counter
from pathlib import Path

ROMAN = re.compile(r"m{0,3}(cm|cd|d?c{0,3})(xc|xl|l?x{0,3})(ix|iv|v?i{0,3})")
TRANSLATION = str.maketrans({"’": "'", "‐": "-", "‑": "-"})
IGNORED = {"compound_known", "marker", "numeric"}


def normalize(term):
    return " ".join(unicodedata.normalize("NFC", term).translate(TRANSLATION).split())


def load_lexicon(path):
    with open(path, encoding="utf-8-sig", newline="") as file:
        return {normalize(row[key]) for row in csv.DictReader(file)
                for key in ("inflection", "lemma") if row[key]}


def load_affixes(path):
    """Read initial and final combining forms; the hyphen marks their position."""
    with open(path, encoding="utf-8-sig") as file:
        affixes = {normalize(line) for line in file if line.strip() and not line.lstrip().startswith("#")}
    prefixes = {a[:-1] for a in affixes if a.endswith("-") and not a.startswith("-")}
    suffixes = {a[1:] for a in affixes if a.startswith("-") and not a.endswith("-")}
    return sorted(prefixes, key=lambda p: (-len(p), p)), suffixes


def components(term, lexicon):
    """Keep known chunks intact, including elisions such as d' and qu'."""
    if term in lexicon:
        return [term]
    for separator in (" ", "-"):
        if separator in term:
            return [part for chunk in term.split(separator)
                    for part in components(chunk, lexicon)]
    return [part for part in re.split(r"(?<=')", term) if part] or [term]


def classify(term, lexicon, prefixes, suffixes):
    """Return a category, component analysis, and unknown components."""
    if term.startswith("[") and term.endswith("]"):
        return "marker", [], []
    if any(char.isnumeric() for char in term):
        return "numeric", [], []
    if any(char.isalpha() and char not in "ªº"
           and unicodedata.category(char) != "Lm"
           and "LATIN" not in unicodedata.name(char, "") for char in term):
        return "non_latin", [], []
    if len(term) == 1:
        return "single_character", [], []
    if term.isalpha() and ROMAN.fullmatch(term):
        return "possible_roman", [], []
    if term.endswith(".") and term.rstrip(".") in lexicon:
        return "punctuated_known", [term.rstrip(".")], []
    if "." in term:
        return "abbreviation_or_fragment", [], []
    if term.startswith(("-", "'")) or term.endswith(("-", "'")):
        return "fragment", [], []
    if any(not (char.isalpha() or unicodedata.category(char).startswith("M")
                or char in " -'") for char in term):
        return "other", [], []
    if any(separator in term for separator in " -'"):
        parts = components(term, lexicon)
        missing = [part for part in parts if part not in lexicon]
        if not missing:
            return "compound_known", parts, []
        # Only explicitly hyphenated components may use final combining forms.
        unresolved = []
        for word in term.split():
            if word in lexicon:
                continue
            chunks = word.split("-")
            for i, chunk in enumerate(chunks):
                if ((i + 1 < len(chunks) and chunk in prefixes)
                        or (i > 0 and chunk in suffixes)):
                    continue
                unresolved.extend(p for p in components(chunk, lexicon) if p not in lexicon)
        if not unresolved and len(missing) < len(parts):
            return "compound_affix", parts, missing
        category = "compound_partial" if len(missing) < len(parts) else "compound_unknown"
        return category, parts, missing
    for prefix in prefixes:
        stem = term[len(prefix):]
        if term.startswith(prefix) and len(stem) >= 4 and stem in lexicon:
            return "possible_prefix", [prefix, stem], [term]
    return "unknown_word", [], [term]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("lexicon", type=Path)
    parser.add_argument("terms", type=Path)
    parser.add_argument("--affixes", type=Path, default=Path(__file__).with_name("affixes.txt"))
    parser.add_argument("--output", type=Path, default=Path("lexical_anomalies.tsv"))
    args = parser.parse_args()
    lexicon = load_lexicon(args.lexicon)
    prefixes, suffixes = load_affixes(args.affixes)
    rows = []
    lowercase = 0
    with args.terms.open(encoding="utf-8-sig", newline="") as file:
        for row in csv.DictReader(file, delimiter="\t"):
            original = row["term"]
            if not original.islower():
                continue
            lowercase += 1
            term = normalize(original)
            if term in lexicon:
                continue
            category, parts, missing = classify(term, lexicon, prefixes, suffixes)
            if category in IGNORED:
                continue
            rows.append((original, int(row["occs"]), category,
                         " | ".join(parts), " | ".join(missing)))
    rows.sort(key=lambda row: (row[2], -row[1], row[0]))
    with args.output.open("w", encoding="utf-8", newline="") as file:
        writer = csv.writer(file, delimiter="\t", lineterminator="\n")
        writer.writerow(("term", "occs", "category", "components", "unknown_parts"))
        writer.writerows(rows)
    counts = Counter(row[2] for row in rows)
    print(f"Lowercase: {lowercase}; review: {len(rows)}")
    for category, count in sorted(counts.items()):
        print(f"{category:26} {count:5}")


if __name__ == "__main__":
    main()
