package tncrema;

import java.util.ArrayList;
import java.util.List;

public final class Diagnostics {

    private Diagnostics() {
    }

    public static List<Class<?>> imageClasses() {
        List<Class<?>> result = new ArrayList<>();
        com.oracle.svm.guest.staging.core.heap.Heap.getHeap().visitLoadedClasses(result::add);
        return result;
    }
}
