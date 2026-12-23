import java.nio.file.Files;
import java.nio.file.Path;

class Sentinel {
    public static void main(String[] args) throws Exception {
        Files.createFile(Path.of(args[0]));
        Thread.sleep(300_000);
    }
}
