import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.UiAutomation;
import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.io.File;

/**
 * CI only: write the same XML as "uiautomator dump" without waiting for an idle screen.
 * Screens that redraw at least once a second (a blinking cursor, a ticking countdown)
 * never give uiautomator the one quiet second it waits for, so it writes nothing.
 * Runs with app_process on the throwaway emulator, using the classes in uiautomator.jar.
 */
public final class ShomerDump {
    public static void main(String[] args) throws Exception {
        Class<?> wrapper = Class.forName("com.android.uiautomator.core.UiAutomationShellWrapper");
        Object shell = wrapper.getDeclaredConstructor().newInstance();
        wrapper.getMethod("connect").invoke(shell);
        try {
            UiAutomation automation = (UiAutomation) wrapper.getMethod("getUiAutomation").invoke(shell);
            if (args.length > 3) {
                printAllWindows(automation);
                return;
            }
            AccessibilityNodeInfo root = null;
            for (int i = 0; i < 20 && root == null; i++) {
                root = automation.getRootInActiveWindow();
                if (root == null) Thread.sleep(250);
            }
            if (root == null) throw new IllegalStateException("no active window");
            Class<?> dumper = Class.forName("com.android.uiautomator.core.AccessibilityNodeInfoDumper");
            dumper.getMethod("dumpWindowToFile", AccessibilityNodeInfo.class, File.class,
                    int.class, int.class, int.class)
                    .invoke(null, root, new File(args[0]), 0, Integer.parseInt(args[1]), Integer.parseInt(args[2]));
            System.out.println("dumped to: " + args[0]);
        } finally {
            wrapper.getMethod("disconnect").invoke(shell);
        }
    }

    /** The notification shade is never the active window: print the texts of every window, with their bounds. */
    private static void printAllWindows(UiAutomation automation) throws Exception {
        AccessibilityServiceInfo info = automation.getServiceInfo();
        info.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
        automation.setServiceInfo(info);
        Thread.sleep(700);
        for (AccessibilityWindowInfo window : automation.getWindows()) print(window.getRoot());
    }

    private static void print(AccessibilityNodeInfo node) {
        if (node == null) return;
        CharSequence text = node.getText() != null ? node.getText() : node.getContentDescription();
        if (text != null && node.isVisibleToUser()) {
            Rect at = new Rect();
            node.getBoundsInScreen(at);
            System.out.println("text\t" + node.getPackageName() + "\t" + at.left + "\t" + at.top + "\t" + at.right
                    + "\t" + at.bottom + "\t" + text.toString().replace('\n', ' '));
        }
        for (int i = 0; i < node.getChildCount(); i++) print(node.getChild(i));
    }
}
