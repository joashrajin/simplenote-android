import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.netbeans.lib.profiler.heap.FieldValue;
import org.netbeans.lib.profiler.heap.GCRoot;
import org.netbeans.lib.profiler.heap.Heap;
import org.netbeans.lib.profiler.heap.HeapFactory;
import org.netbeans.lib.profiler.heap.Instance;
import org.netbeans.lib.profiler.heap.JavaClass;
import org.netbeans.lib.profiler.heap.ObjectArrayInstance;
import org.netbeans.lib.profiler.heap.ObjectFieldValue;
import org.netbeans.lib.profiler.heap.PrimitiveArrayInstance;
import org.netbeans.lib.profiler.heap.Value;

// Temporary: prints the nearest GC root path to every instance of the classes named, grouped by path.
public class HeapRoots {
    private static Heap HEAP;

    public static void main(String[] args) throws Exception {
        Heap heap = HeapFactory.createHeap(new File(args[0]));
        HEAP = heap;
        Map<String, Integer> keys = new HashMap<>();
        for (Object c : heap.getAllClasses()) {
            JavaClass javaClass = (JavaClass) c;
            if (!javaClass.getName().startsWith("org.mockito.internal.util.concurrent.WeakConcurrentMap$")) continue;
            for (Object o : javaClass.getInstances()) {
                Object referent = ((Instance) o).getValueOfField("referent");
                String kind = referent instanceof Instance ? ((Instance) referent).getJavaClass().getName() : "cleared";
                keys.merge(javaClass.getName() + " -> " + kind, 1, Integer::sum);
            }
        }
        System.out.println("== mockito weak keys");
        keys.entrySet().stream().sorted((x, y) -> y.getValue() - x.getValue()).limit(40)
                .forEach(e -> System.out.println(e.getValue() + "x " + e.getKey()));
        for (int a = 1; a < args.length; a++) {
            Map<String, Integer> groups = new HashMap<>();
            int total = 0;
            for (Object c : heap.getAllClasses()) {
                JavaClass javaClass = (JavaClass) c;
                if (!javaClass.getName().equals(args[a])) continue;
                List<?> instances = javaClass.getInstances();
                int step = Math.max(1, instances.size() / 2000);
                for (int i = 0; i < instances.size(); i += step) {
                    total++;
                    groups.merge(path(heap, (Instance) instances.get(i)), 1, Integer::sum);
                }
                System.out.println("(sampled " + total + " of " + instances.size() + ")");
            }
            System.out.println("== " + args[a] + ": " + total + " instances");
            groups.entrySet().stream().sorted((x, y) -> y.getValue() - x.getValue()).limit(12)
                    .forEach(e -> System.out.println("---- " + e.getValue() + "x\n" + e.getKey()));
        }
    }

    private static String path(Heap heap, Instance target) {
        List<String> steps = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        Instance current = target;
        while (current != null && seen.add(current.getInstanceId()) && steps.size() < 60) {
            Instance next = current.getNearestGCRootPointer();
            String name = current.getJavaClass().getName();
            if (next == null || next == current) {
                GCRoot root = heap.getGCRoot(current);
                steps.add(0, "ROOT " + (root == null ? "?" : root.getKind()) + " " + describe(current));
                break;
            }
            steps.add(0, describe(next) + " -" + field(heap, next, current) + "-> ");
            current = next;
        }
        return String.join("\n", steps) + "\n  " + target.getJavaClass().getName();
    }

    private static String describe(Instance instance) {
        String name = instance.getJavaClass().getName();
        if (name.equals("java.util.concurrent.ConcurrentHashMap$Node")) {
            Object value = instance.getValueOfField("val");
            Object key = instance.getValueOfField("key");
            if (value instanceof Instance && key instanceof Instance
                    && ((Instance) value).getJavaClass().getName().contains("MockMethodInterceptor")) {
                Object mock = ((Instance) key).getValueOfField("referent");
                if (!(mock instanceof Instance)) {
                    return name + " [mock already collected, entry not yet removed]";
                }
                if (mock instanceof Instance) {
                    Instance m = (Instance) mock;
                    return name + " [mock " + m.getJavaClass().getName() + " kept by: " + shortPath(m) + "]";
                }
            }
        }
        if (name.equals("java.lang.Thread") || name.endsWith("Thread")) {
            for (Object v : instance.getFieldValues()) {
                FieldValue fv = (FieldValue) v;
                if (fv.getField().getName().equals("name") && fv instanceof ObjectFieldValue) {
                    name += "(" + text(((ObjectFieldValue) fv).getInstance()) + ")";
                }
            }
        }
        return name;
    }

    private static String shortPath(Instance target) {
        List<String> steps = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        Instance current = target;
        while (current != null && seen.add(current.getInstanceId()) && steps.size() < 25) {
            Instance next = current.getNearestGCRootPointer();
            if (next == null || next == current) {
                steps.add("ROOT");
                break;
            }
            steps.add(next.getJavaClass().getName() + "." + field(HEAP, next, current));
            current = next;
        }
        return String.join(" <- ", steps);
    }

    private static boolean same(Instance a, Instance b) {
        return a != null && b != null && a.getInstanceId() == b.getInstanceId();
    }

    private static String text(Instance string) {
        if (string == null) return "null";
        Object value = string.getValueOfField("value");
        if (!(value instanceof PrimitiveArrayInstance)) return "?";
        StringBuilder out = new StringBuilder();
        for (Object b : ((PrimitiveArrayInstance) value).getValues()) {
            String digits = String.valueOf(b);
            out.append(digits.length() == 1 ? digits : String.valueOf((char) Integer.parseInt(digits)));
        }
        return out.toString();
    }

    private static String field(Heap heap, Instance from, Instance to) {
        if (from instanceof ObjectArrayInstance) return "[]";
        for (Object v : from.getFieldValues()) {
            if (v instanceof ObjectFieldValue && same(((ObjectFieldValue) v).getInstance(), to)) {
                return ((FieldValue) v).getField().getName();
            }
        }
        JavaClass owner = heap.getJavaClassByID(from.getInstanceId());
        if (owner != null) {
            for (Object v : owner.getStaticFieldValues()) {
                if (v instanceof ObjectFieldValue && same(((ObjectFieldValue) v).getInstance(), to)) {
                    return "static " + owner.getName() + "." + ((FieldValue) v).getField().getName();
                }
            }
        }
        return "?";
    }
}
