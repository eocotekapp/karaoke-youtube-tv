#!/usr/bin/env python3
"""Extract the phone panel HTML (PAGE string) from RemoteServer.java.

Usage: python3 extract_page.py [RemoteServer.java] [out.html]
Default: ~/workspace/karaoke-apk/src/vn/karaoke/youtube/RemoteServer.java
         /tmp/v64-page.html

Parses the Java string literal concatenation for `PAGE` (handling
Java escapes incl. \\uXXXX) and writes the raw panel HTML. The
extracted file is what jsdom / WebKit tests load — the same bytes
the box serves at /panel.
"""
import re
import sys
import os

JAVA_ESCAPES = {
    'n': '\n', 'r': '\r', 't': '\t', 'b': '\b', 'f': '\f',
    "'": "'", '"': '"', '\\': '\\',
}


def java_unescape(s):
    out = []
    i = 0
    while i < len(s):
        c = s[i]
        if c != '\\':
            out.append(c)
            i += 1
            continue
        if i + 1 >= len(s):
            out.append('\\')
            break
        n = s[i + 1]
        if n == 'u':
            out.append(chr(int(s[i + 2:i + 6], 16)))
            i += 6
        elif n in JAVA_ESCAPES:
            out.append(JAVA_ESCAPES[n])
            i += 2
        elif n in '01234567':
            j = i + 1
            oct_digits = ''
            while j < len(s) and j < i + 4 and s[j] in '01234567':
                oct_digits += s[j]
                j += 1
            out.append(chr(int(oct_digits, 8)))
            i = j
        else:
            out.append(n)
            i += 2
    return ''.join(out)


def extract(java_path):
    src = open(java_path, encoding='utf-8').read()
    m = re.search(r'private\s+static\s+final\s+String\s+PAGE\s*=\s*', src)
    if not m:
        raise SystemExit('PAGE declaration not found in ' + java_path)
    i = m.end()
    parts = []
    n = len(src)
    # v1.0.64: the page inlines three.js via `+ ThreeJsSrc.SRC +`.
    # Substitute the real UMD source so the extracted page is byte
    # identical to what the box serves (same replacement as the
    # codegen: a literal "</script" would close the <script> tag).
    three_path = os.path.normpath(os.path.join(
        os.path.dirname(os.path.abspath(java_path)),
        '..', '..', '..', '..', 'libs', 'three.min.js'))
    three_src = None
    while i < n:
        while i < n and src[i] in ' \t\r\n+':
            i += 1
        if i >= n:
            break
        if src[i] == ';':
            break
        if src[i] == '"':
            # parse one Java string literal
            i += 1
            buf = []
            while i < n:
                c = src[i]
                if c == '\\':
                    buf.append(src[i:i + 2])
                    i += 2
                    continue
                if c == '"':
                    break
                buf.append(c)
                i += 1
            if i >= n:
                raise SystemExit('unterminated string literal')
            i += 1  # closing quote
            parts.append(java_unescape(''.join(buf)))
            continue
        # Java identifier (e.g. ThreeJsSrc.SRC) spliced into the page
        m2 = re.match(r'[A-Za-z_][A-Za-z0-9_.]*', src[i:])
        if not m2:
            raise SystemExit('unexpected char %r at offset %d' % (src[i], i))
        ident = m2.group(0)
        i += len(ident)
        if ident == 'ThreeJsSrc.SRC':
            if three_src is None:
                with open(three_path, encoding='utf-8') as f:
                    three_src = f.read().replace('</script', '<\\/script')
            parts.append(three_src)
        else:
            raise SystemExit('unsupported identifier in PAGE: ' + ident)
    return ''.join(parts)


def main():
    java_path = sys.argv[1] if len(sys.argv) > 1 else os.path.expanduser(
        '~/workspace/karaoke-apk/src/vn/karaoke/youtube/RemoteServer.java')
    out_path = sys.argv[2] if len(sys.argv) > 2 else '/tmp/v64-page.html'
    html = extract(java_path)
    with open(out_path, 'w', encoding='utf-8') as f:
        f.write(html)
    print('wrote %s (%d chars)' % (out_path, len(html)))
    assert html.startswith('<!DOCTYPE html>'), 'page does not start with doctype'
    assert html.rstrip().endswith('</html>'), 'page does not end with </html>'


if __name__ == '__main__':
    main()
