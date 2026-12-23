# usage: search_flake.py as-is|settled|forced
import re,sys
mode=sys.argv[1]
T='Simplenote/src/test/java/com/automattic/simplenote/NotesActivityTabletTrashedNoteTest.kt'
s=open(T).read()
names=['aNoteTrashedElsewhereDuringAnEmptySearchKeepsSearchOpen','theOpenNoteTrashedElsewhereDuringASearchKeepsSearchOpen']
out=''
for n in names:
    m=re.search(r'    @Test\n    fun '+n+r'\(\) \{\n.*?\n    \}\n\n',s,re.S); b=m.group(0)
    if mode!='as-is': b=b.replace('        openNotes()\n','        openNotes()\n        settle()\n')
    if mode=='forced':
        if 'setQuery' not in b: continue
        b=b.replace('.setQuery("note", true)\n','.setQuery("note", true)\n        controller.get().invalidateOptionsMenu()\n')
    for i in range(1 if mode=='forced' else 25): out+=b.replace(f'fun {n}() {{\n',f'fun {n}Run{i}() {{\n        println("PROBETEST {n}Run{i}")\n')
a=s.index('    @Test\n'); z=s.index('    private fun searchItem()')
open(T,'w').write(s[:a]+out+s[z:])
N='Simplenote/src/main/java/com/automattic/simplenote/NotesActivity.kt'
s=open(N).read()
k='    override fun onCreateOptionsMenu(menu: Menu): Boolean {\n'
assert s.count(k)==1
s=s.replace(k,'''    override fun invalidateOptionsMenu() {
        val from = Throwable().stackTrace.drop(1).filter { "simplenote" in it.className }.take(4)
        println("PROBEMENU asked open=${mSearchMenuItem?.isActionViewExpanded} query=${mSearchView?.query} $from")
        super.invalidateOptionsMenu()
    }

'''+k+'        println("PROBEMENU rebuilt query=${mSearchView?.query} tablet=$mTabletSearchQuery")\n')
open(N,'w').write(s)
