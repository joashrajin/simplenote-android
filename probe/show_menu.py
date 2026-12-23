import glob,html,re
s=html.unescape(open(glob.glob("Simplenote/build/test-results/**/TEST-*TrashedNoteTest.xml",recursive=True)[0],errors="ignore").read())
print("PROBESUITE",re.search("<testsuite [^>]*",s).group(0)[:260])
bad=set(re.findall(r'<testcase name="([^"]+)"[^>]*>\s*<failure',s))
blocks=re.split(r"PROBETEST (\w+)",s)[1:]
shown=0
for name,text in zip(blocks[::2],blocks[1::2]):
    if name in bad or shown==0:
        shown+=1
        if shown>4: break
        print("PROBEBLOCK",name,"FAILED" if name in bad else "ok")
        for l in text.splitlines():
            if "PROBEMENU" in l: print("   ",l[:420])
