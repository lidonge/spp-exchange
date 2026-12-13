#!/usr/bin/env python3
"""Fair line count (one rule for both sides): code lines only, split into DECL (data declarations) and LOGIC (behaviour).

Usage: tools/loc.py UPSTREAM_DIR < tools/loc-slice.txt      original side
       tools/loc.py --spp spp/*.spp                          S++ side

Counting rule (layout-neutral, identical on both sides and in every language: S++, Java, Ruby, Go, Rust, C#, Python, PHP, TypeScript):
  1. Not counted: blank lines, comment-only lines, import/using/use/package/namespace/require lines, and lines that contain only
     opening or closing delimiters or block terminators: `{` `}` `)` `]` `;` `,` combinations such as `});` `];` `},` `));`,
     and Ruby `end` (so brace-only lines in Go/Rust/Java/C#/S++ never count).
  2. A statement or declaration wrapped over several physical lines counts as ONE line. Physical lines are joined while
     brackets ( ) [ ] opened on the statement are still open, while the previous line ends with a continuation token
     (a Ruby comma, or a binary operator such as + - * / % = && || -> => << or a dot, or a Ruby trailing backslash), and when the next
     line starts with a dot-chain (`.call`, `&.call`) or a leading operator (&& || + ? : =>). A line that ends by opening a
     block (`{`, Ruby `do |x|`) is never joined with the following lines, so statements inside a lambda or block count separately.
  3. Blank and comment-only lines stay excluded (Ruby # and =begin/=end; Go, C#, Java, Rust and S++ // and /* */).
  4. The decl/logic split is kept: a counted line belongs to the kind of the top-level declaration it starts in.
Layout (line breaks, brace placement, wrapping) therefore does not change the count.

Original side, one spec line per counted range:  KIND PATH[:RANGE[,RANGE...]], RANGE = FIRST-LAST or one LINE   (# starts a comment)
  KIND decl   class/struct/record/enum headers and their fields, properties, attributes, constants, ActiveRecord
              associations/attribute/enum lines, schema or migration column lines the slice reads or writes,
              exception and event types whose S++ counterpart is declared; closing braces/`end` of pure data types.
  KIND logic  signatures and bodies of the methods/functions that carry the translated behaviour (guards,
              validations, calculations, state changes), with their closing braces/`end`.
  Out of scope code (persistence wiring, DI, logging, serialization, API hosts, behaviour not translated) is not listed.
S++ side: every top-level service (check, calculate, query, update, ..., Scenario) and prefab function is LOGIC;
  everything else (domain, Enum, Entity, Role, Contract, const) is DECL. APP files are not counted."""
import re, sys

def code_lines(lines, ruby):
    out, blk = [], False
    for l in lines:
        s = l.strip()
        if ruby:
            if s.startswith('=begin'): blk = True; continue
            if blk:
                if s.startswith('=end'): blk = False
                continue
            if not s or s.startswith('#'): continue
            if re.match(r"(require|require_relative)\s", s): continue
        else:
            if blk:
                if '*/' in s: blk = False; s = s.split('*/', 1)[1].strip()
                else: continue
            if s.startswith('/*'):
                if '*/' not in s: blk = True
                continue
            if not s or s.startswith('//') or s.startswith('*'): continue
            if s.startswith(('import ', 'package ')): continue
            if s.startswith(('using ', 'namespace ', 'use ')) and s.endswith(';') and not s.startswith('using ('): continue
        out.append(l)
    return out

def go_imports(lines):
    """Drop Go import blocks: import ( ... )."""
    out, blk = [], False
    for l in lines:
        s = l.strip()
        if s == 'import (': blk = True; continue
        if blk:
            if s == ')': blk = False
            continue
        out.append(l)
    return out


STR = re.compile(r'"(?:\\.|[^"\\])*"')
CHR = re.compile(r"'(?:\\.|[^'\\])'")
RSTR = re.compile(r"'(?:\\.|[^'\\])*'")
DELIM = re.compile(r'^(?:end\b|[\s{}()\[\];,])*$')
TRAIL = re.compile(r'(?:(?<!\+)\+|(?<!-)-|\*|/|%|=|&&|\|\||->|=>|<<|\.|\\)$')
LEAD = re.compile(r'^(?:\.[A-Za-z_]|&\.|&&|\|\||\+\s|\?\s|:\s|=>)')
OPENER = re.compile(r'(?:\{|\bdo|\bdo\s*\|[^|]*\||\{\s*\|[^|]*\|)$')

def bare(s, ruby):
    """Line without string literals and trailing comment, for bracket and token tests."""
    s = STR.sub('""', s)
    s = RSTR.sub("''", s) if ruby else CHR.sub("''", s)
    s = re.sub(r'\s#.*$' if ruby else r'\s*//.*$', '', s) if (ruby or '//' in s) else s
    return s.strip()

def logical(lines, ruby):
    """Counted logical lines as (first physical line, brace depth where it starts)."""
    out = []; bd = 0; pend = False; pd = 0
    for l in code_lines(lines, ruby):
        b = bare(l, ruby)
        start = bd
        bd += b.count('{') - b.count('}')
        if pend or (out and LEAD.match(b)):
            pass                                   # continuation of the previous counted line
        elif DELIM.match(b):
            pend = False; pd = 0; continue         # delimiter-only line
        else:
            out.append((l, start)); pd = 0
        pd = max(0, pd + b.count('(') + b.count('[') - b.count(')') - b.count(']'))
        if OPENER.search(b): pd = 0; pend = False
        else: pend = pd > 0 or bool(TRAIL.search(b)) or (ruby and b.endswith(','))
    return out

def read(path):
    return open(path, encoding='utf-8').read().split('\n')

def count(path, ranges=None):
    src = read(path)
    if ranges:
        sel = []
        for a, b in ranges: sel += src[a - 1:b]
        src = sel
    if path.endswith('.go'): src = go_imports(src)
    return len(logical(src, path.endswith(('.rb', '.py'))))   # '#' comment languages

SERVICE = re.compile(r"^\s*(prefab\b|(readonly\s+)?Scenario\b|(quantum\s+)?(atomic\s+)?(check|calculate|query|update|insert|delete)\b)")

def spp_split(path):
    decl = logic = 0; kind = None
    for l, d in logical(read(path), False):
        if d == 0:
            kind = 'logic' if SERVICE.match(l) else 'decl'
        if kind == 'logic': logic += 1
        else: decl += 1
    return decl, logic

def ratio(a, b): return ('%.2f' % (a / b)) if b else '-'

if sys.argv[1] == '--spp':
    td = tl = 0
    for p in sys.argv[2:]:
        d, g = spp_split(p); td += d; tl += g
        print('%5d decl %5d logic  %s' % (d, g, p))
    print('%5d decl %5d logic %5d TOTAL' % (td, tl, td + tl))
else:
    root = sys.argv[1]; tot = {'decl': 0, 'logic': 0}
    for spec in sys.stdin:
        spec = spec.split(' #')[0].strip()
        if not spec or spec.startswith('#'): continue
        kind, path = spec.split(None, 1)
        assert kind in tot, spec
        p, _, r = path.partition(':')
        ranges = [tuple(map(int, (x + '-' + x).split('-')[:2] if '-' not in x else x.split('-'))) for x in r.split(',')] if r else None
        n = count(root + '/' + p, ranges); tot[kind] += n
        print('%5d %-5s %s' % (n, kind, path))
    print('%5d decl %5d logic %5d TOTAL' % (tot['decl'], tot['logic'], tot['decl'] + tot['logic']))
