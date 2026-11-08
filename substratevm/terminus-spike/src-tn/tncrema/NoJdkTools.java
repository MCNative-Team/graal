package tncrema;

import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;

@TargetClass(javax.tools.ToolProvider.class)
final class NoJdkTools {
    @Substitute
    public static javax.tools.JavaCompiler getSystemJavaCompiler() {
        return null;
    }

    @Substitute
    public static javax.tools.DocumentationTool getSystemDocumentationTool() {
        return null;
    }
}
