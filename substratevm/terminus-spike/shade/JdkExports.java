import java.lang.module.ModuleDescriptor;
import java.lang.module.ModuleFinder;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

public class JdkExports {
    private static final TreeMap<String, Set<String>> TARGETS = new TreeMap<>();

    public static void main(String[] args) {
        Set<String> relocated = new HashSet<>();
        ModuleFinder.of(Arrays.stream(args).map(Path::of).toArray(Path[]::new)).findAll().forEach(m -> relocated.add(m.descriptor().name()));
        ModuleFinder.ofSystem().findAll().forEach(reference -> {
            ModuleDescriptor m = reference.descriptor();
            if (m.name().startsWith("tn.")) {
                return;
            }
            Set<String> concealed = new HashSet<>(m.packages());
            for (var e : m.exports()) {
                concealed.remove(e.source());
                addQualified("exports", m, e.source(), e.targets(), relocated);
            }
            for (var o : m.opens()) {
                concealed.remove(o.source());
                addQualified("opens", m, o.source(), o.targets(), relocated);
            }
            if (m.name().equals("jdk.internal.vm.ci")) {
                m.exports().stream().filter(ModuleDescriptor.Exports::isQualified).forEach(e -> concealed.add(e.source()));
                for (String p : concealed) {
                    for (String module : relocated) {
                        if (module.startsWith("tn.")) {
                            add("exports", m, p, module);
                        }
                    }
                    add("opens", m, p, "tn.jdk.graal.compiler");
                }
            }
        });
        TARGETS.forEach((option, targets) -> targets.forEach(target -> System.out.println(option + "=" + target)));
    }

    private static void addQualified(String kind, ModuleDescriptor m, String pkg, Set<String> targets, Set<String> relocated) {
        for (String t : targets) {
            if (relocated.contains("tn." + t)) {
                add(kind, m, pkg, "tn." + t);
            }
        }
    }

    private static void add(String kind, ModuleDescriptor m, String pkg, String target) {
        TARGETS.computeIfAbsent("--add-" + kind + "=" + m.name() + "/" + pkg, _ -> new TreeSet<>()).add(target);
    }
}
