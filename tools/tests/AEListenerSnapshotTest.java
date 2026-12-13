import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;

import coint.ae2.ListenerSnapshot;

/** Run with the assembled mod, e.g. java -cp build/libs/cointcore-v2.0.2.jar tools/tests/AEListenerSnapshotTest.java */
public final class AEListenerSnapshotTest {

    private static final class Listeners extends LinkedHashMap<String, Object> {

        int walks;

        @Override
        public Set<Map.Entry<String, Object>> entrySet() {
            walks++;
            return super.entrySet();
        }
    }

    public static void main(String[] args) {
        Listeners live = new Listeners();
        Object original = new String("token");
        Object replacement = new String("token");
        live.put("terminal", original);
        live.put("bus", null);
        ListenerSnapshot<String, Object> listeners = new ListenerSnapshot<>(live);
        for (int i = 0; i < 10_000; i++) {
            Iterator<Entry<String, Object>> walk = listeners.iterator();
            check(walk.next().getValue() == original && walk.next().getKey().equals("bus") && !walk.hasNext());
        }
        check(live.walks == 1);

        Iterator<Entry<String, Object>> outer = listeners.iterator();
        check(outer.next().getValue() == original);
        live.put("terminal", replacement);
        live.remove("bus");
        live.put("hatch", null);
        listeners.invalidate();

        Iterator<Entry<String, Object>> nested = listeners.iterator();
        check(nested.next().getValue() == replacement);
        outer.remove();
        check(live.get("terminal") == replacement);
        check(outer.next().getKey().equals("bus") && !outer.hasNext());
        check(nested.next().getKey().equals("hatch") && !nested.hasNext());
        nested.remove();
        check(!live.containsKey("hatch"));

        Iterator<Entry<String, Object>> remaining = listeners.iterator();
        check(remaining.next().getValue() == replacement && !remaining.hasNext());
        remaining.remove();
        check(live.isEmpty() && !listeners.iterator().hasNext());
        System.out.println("AE2 listener snapshot checks passed");
    }

    private static void check(boolean passed) {
        if (!passed) throw new AssertionError();
    }
}
