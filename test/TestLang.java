import java.io.FileInputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import net.minecraft.client.resources.Locale;

/** 离线验证: vanilla Locale 能否解析 assets/modellite/lang/zh_cn.lang (格式/编码/key)。 */
public class TestLang {
    public static void main(String[] args) throws Exception {
        Locale locale = new Locale();
        Method load = Locale.class.getDeclaredMethod("loadLocaleData", InputStream.class);
        load.setAccessible(true);
        try (InputStream in = new FileInputStream("assets/modellite/lang/zh_cn.lang")) {
            load.invoke(locale, in);
        }
        String[][] checks = {
            {"modellite.mode.1", "仅关节"},
            {"modellite.prefix", "§a[羽量]§f "},
            {"modellite.chat.applied", null},
            {"modellite.quality.10", "8 视角/1tick 高清"},
        };
        Method fmt = Locale.class.getMethod("formatMessage", String.class, Object[].class);
        boolean ok = true;
        for (String[] c : checks) {
            Object r = fmt.invoke(locale, c[0], new Object[0]);
            String got = (String) r;
            boolean pass = c[1] == null ? (!got.equals(c[0])) : got.equals(c[1]);
            System.out.println((pass ? "[PASS] " : "[FAIL] ") + c[0] + " -> " + got);
            if (!pass) ok = false;
        }
        // 带参数的
        Object r = fmt.invoke(locale, "modellite.chat.mode", new Object[]{3, "末梢缩短", 42});
        System.out.println("[INFO] chat.mode -> " + r);
        System.out.println(ok ? "=== LANG OK ===" : "=== LANG FAIL ===");
    }
}
