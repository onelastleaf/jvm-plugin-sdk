package onelastleaf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import clojure.java.api.Clojure;
import clojure.lang.IFn;
import org.junit.jupiter.api.Test;
import org.onelastleaf.plugin.sdk.ActionResult;

final class PluginSdkTest {
    @Test
    void loadsTheNamespaceAndCallsItsPublicFunctions() {
        IFn require = Clojure.var("clojure.core", "require");
        require.invoke(Clojure.read("onelastleaf.plugin-sdk"));

        IFn plugin = Clojure.var("onelastleaf.plugin-sdk", "plugin");
        IFn stringResult = Clojure.var("onelastleaf.plugin-sdk", "string-result");

        assertNotNull(plugin.invoke("org.example.clojure", "0.1.0"));
        var result = (ActionResult) stringResult.invoke("value");
        assertEquals("value", result.result().getStringValue());
    }
}
