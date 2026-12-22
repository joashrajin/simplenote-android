import glob,re,html
n=0
for f in sorted(glob.glob("Simplenote/build/test-results/**/TEST-*.xml",recursive=True)):
    s=open(f,errors="ignore").read()
    print("SUITE",re.search(r'<testsuite [^>]*',s).group(0)[:200])
    for m in re.finditer(r'<testcase name="([^"]+)"[^>]*>\s*<failure message="([^"]*)"[^>]*>(.{0,900})',s,re.S):
        n+=1; print("PROBEFAIL",m.group(1),"|",html.unescape(m.group(2))[:4000].replace("\n"," "));
        print("   ","\n    ".join(l for l in m.group(3).splitlines() if "simplenote" in l)[:500])
print("PROBEFAILS",n)
