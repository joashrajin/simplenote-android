"""Turns the rehearsal run's results into check-run annotations (readable through the API)."""
import glob
import os
import re
import xml.etree.ElementTree as ET


def esc(s):
    return s.replace('%', '%25').replace('\r', '').replace('\n', '%0A')


def annotate(level, title, lines):
    body = '\n'.join(lines)[:60000]
    print(f'::{level} title={title}::{esc(body)}')


outcomes = {k: os.environ.get('R_' + k, '') for k in ['ASSEMBLE', 'UNIT', 'LINT', 'ROBORAZZI', 'COVERAGE']}
annotate('notice', 'outcomes', [f'{k}={v}' for k, v in outcomes.items()])

# Unit test failures
failed, total = [], 0
for f in glob.glob('**/build/test-results/testDebugUnitTest/TEST-*.xml', recursive=True):
    try:
        root = ET.parse(f).getroot()
    except ET.ParseError:
        continue
    for tc in root.iter('testcase'):
        total += 1
        for kind in ('failure', 'error'):
            el = tc.find(kind)
            if el is not None:
                msg = (el.get('message') or el.text or '').strip().splitlines()
                failed.append(f"{tc.get('classname')}.{tc.get('name')}: {(msg[0] if msg else '')[:300]}")
annotate('notice', 'unit-count', [f'tests={total} failed={len(failed)}'])
if failed:
    annotate('error', 'unit-failures', failed[:200])

# Compile errors and first failure lines from logs
for name in ['assemble', 'unit', 'lint', 'roborazzi', 'coverage']:
    p = f'{name}.log'
    if not os.path.exists(p):
        continue
    text = open(p, errors='replace').read()
    errs = [l for l in text.splitlines() if re.match(r'^e: ', l) or 'error:' in l and '.java:' in l]
    wrong = re.findall(r"\* What went wrong:\n(.*?)\n\* Try:", text, re.S)
    out = errs[:80] + [w.strip()[:1500] for w in wrong[:5]]
    if out:
        annotate('error', f'{name}-log', out)

# Lint issues (errors only)
for f in glob.glob('**/build/reports/lint-results-debug.xml', recursive=True) + glob.glob('**/build/intermediates/lint_intermediate_text_report/**/*.txt', recursive=True):
    if f.endswith('.xml'):
        try:
            root = ET.parse(f).getroot()
        except ET.ParseError:
            continue
        issues = []
        for i in root.iter('issue'):
            if i.get('severity') in ('Error', 'Fatal'):
                loc = i.find('location')
                where = f"{loc.get('file')}:{loc.get('line')}" if loc is not None else ''
                issues.append(f"{i.get('id')} {where} {i.get('message')[:200]}")
        if issues:
            annotate('error', f'lint-{f}', issues[:100])

# Roborazzi failures: list compare images written
diffs = glob.glob('**/build/outputs/roborazzi/**/*_compare.png', recursive=True)
if diffs:
    annotate('error', 'roborazzi-diffs', diffs[:100])

# Coverage: top 20 Kotlin files by missed lines
for f in glob.glob('**/build/reports/coverage/test/debug/report.xml', recursive=True) + glob.glob('**/build/reports/coverage/**/report.xml', recursive=True):
    root = ET.parse(f).getroot()
    rows = []
    tot_m = tot_c = 0
    for pkg in root.iter('package'):
        for sf in pkg.iter('sourcefile'):
            line = [c for c in sf.findall('counter') if c.get('type') == 'LINE']
            if not line:
                continue
            m, c = int(line[0].get('missed')), int(line[0].get('covered'))
            tot_m += m
            tot_c += c
            rows.append((m, c, pkg.get('name') + '/' + sf.get('name')))
    kt = sorted([r for r in rows if r[2].endswith('.kt')], reverse=True)
    java = sorted([r for r in rows if r[2].endswith('.java')], reverse=True)
    out = [f'report={f} total_lines_missed={tot_m} covered={tot_c} pct={100*tot_c/max(1,tot_m+tot_c):.1f}']
    for tag, data in (('KT', kt[:30]), ('JAVA', java[:10])):
        for m, c, n in data:
            out.append(f'{tag} {n} missed={m} covered={c} pct={100*c/max(1,m+c):.1f}')
    for lvl in root.findall('counter'):
        out.append(f"overall {lvl.get('type')} missed={lvl.get('missed')} covered={lvl.get('covered')}")
    annotate('notice', 'coverage', out)
    break
