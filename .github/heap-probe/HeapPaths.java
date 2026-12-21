import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import shark.ApplicationLeak;
import shark.CloseableHeapGraph;
import shark.FilteringLeakingObjectFinder;
import shark.HeapAnalysis;
import shark.HeapAnalysisSuccess;
import shark.HeapAnalyzer;
import shark.HeapObject;
import shark.HprofHeapGraph;
import shark.HprofIndex;
import shark.Leak;
import shark.LeakTrace;
import shark.LibraryLeak;
import shark.MetadataExtractor;

// Temporary: prints the shortest path from a GC root to every kept instance of the classes named, grouped.
public class HeapPaths {
    public static void main(String[] args) throws Exception {
        File file = new File(args[0]);
        Set<String> targets = new HashSet<>(Arrays.asList(args).subList(1, args.length));
        try (CloseableHeapGraph graph = HprofHeapGraph.Companion.openHeapGraph(
                file, null, HprofIndex.Companion.defaultIndexedGcRootTags())) {
            for (String name : targets) {
                int[] count = {0};
                graph.getClasses().iterator().forEachRemaining(c -> {
                    if (c.getName().equals(name)) {
                        c.getInstances().iterator().forEachRemaining(i -> count[0]++);
                    }
                });
                System.out.println("== " + name + ": " + count[0] + " instances");
            }
            FilteringLeakingObjectFinder finder = new FilteringLeakingObjectFinder(Collections.singletonList(
                    heapObject -> heapObject instanceof HeapObject.HeapInstance
                            && targets.contains(((HeapObject.HeapInstance) heapObject).getInstanceClassName())));
            HeapAnalyzer analyzer = new HeapAnalyzer(step -> { });
            HeapAnalysis analysis = analyzer.analyze(file, graph, finder, Collections.emptyList(), true,
                    Collections.emptyList(), MetadataExtractor.Companion.getNO_OP());
            if (!(analysis instanceof HeapAnalysisSuccess)) {
                System.out.println(analysis);
                return;
            }
            HeapAnalysisSuccess success = (HeapAnalysisSuccess) analysis;
            List<Leak> leaks = new ArrayList<>();
            leaks.addAll(success.getApplicationLeaks());
            leaks.addAll(success.getLibraryLeaks());
            leaks.sort((a, b) -> Long.compare(size(b), size(a)));
            for (Leak leak : leaks) {
                System.out.println("---- " + leak.getLeakTraces().size() + " kept, retained "
                        + size(leak) / 1048576 + " MB");
                System.out.println(leak.getLeakTraces().get(0).toSimplePathString());
            }
        }
    }

    private static long size(Leak leak) {
        Integer total = leak.getTotalRetainedHeapByteSize();
        return total == null ? 0 : total;
    }
}
