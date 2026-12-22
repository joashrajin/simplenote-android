import glob, sys, xml.etree.ElementTree as ET
total, failed = 0, []
for f in glob.glob('Simplenote/build/test-results/testDebugUnitTest/*.xml'):
    for case in ET.parse(f).getroot().iter('testcase'):
        total += 1
        problem = case.find('failure') if case.find('failure') is not None else case.find('error')
        if problem is not None:
            failed.append((case.get('classname').split('.')[-1], case.get('name'), (problem.get('message') or '')[:160].replace('\n', ' ')))
print(f'PROBE {sys.argv[1]}: {total} tests, {len(failed)} failed')
for c, n, m in sorted(failed):
    print(f'PROBE   {c}.{n} :: {m}')
