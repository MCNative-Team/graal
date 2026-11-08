import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.attribute.ModuleAttribute;
import java.lang.classfile.attribute.ModuleProvideInfo;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public class StripProvides {
    public static void main(String[] args) throws Exception {
        Path path = Path.of(args[0]);
        List<String> prefixes = List.of(args).subList(1, args.length);
        ClassFile cf = ClassFile.of();
        ClassModel model = cf.parse(Files.readAllBytes(path));
        byte[] result = cf.transformClass(model, (builder, element) -> {
            if (element instanceof ModuleAttribute module) {
                List<ModuleProvideInfo> kept = module.provides().stream()
                                .filter(p -> prefixes.stream().noneMatch(prefix -> p.provides().asInternalName().replace('/', '.').startsWith(prefix)))
                                .toList();
                for (ModuleProvideInfo p : module.provides()) {
                    if (!kept.contains(p)) {
                        System.out.println("removed provides " + p.provides().asInternalName() + " from " + module.moduleName().name().stringValue());
                    }
                }
                builder.with(ModuleAttribute.of(module.moduleName(), module.moduleFlagsMask(), module.moduleVersion().orElse(null),
                                module.requires(), module.exports(), module.opens(), module.uses(), kept));
            } else {
                builder.with(element);
            }
        });
        Files.write(path, result);
    }
}
