import com.intellij.ide.startup.StartupActionScriptManager;
import com.intellij.openapi.application.PathManager;
import java.nio.file.Files;
import java.nio.file.Path;

/** Runs the regular IDE's update queue only inside the synthetic normal profile. */
class ApplyTestQueue {
  public static void main(String[] args) throws Exception {
    Path root = Path.of(args[0]).toRealPath();
    Path system = PathManager.getSystemDir().toRealPath();
    if (!Files.isRegularFile(root.resolve(".lightedit-test")) || !system.equals(root.resolve("Custom IDEA system"))) {
      throw new IllegalArgumentException("Unexpected test profile");
    }
    StartupActionScriptManager.executeActionScript();
  }
}
