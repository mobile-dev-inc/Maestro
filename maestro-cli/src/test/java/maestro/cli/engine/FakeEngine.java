package maestro.cli.engine;

import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Properties;

/**
 * Stands in for an engine in ClientProcessTest. It writes down how it was started, then does what
 * FAKE_ENGINE_ACTION says: an action, and after a space what the action is given. One class of plain Java, so
 * that the test can pack it into a jar of its own.
 */
public class FakeEngine extends Thread {

    public static void main(String[] args) throws Exception {
        String report = System.getenv("FAKE_ENGINE_REPORT");
        if (report != null) {
            Properties started = new Properties();
            started.setProperty("args", String.valueOf(args.length));
            for (int i = 0; i < args.length; i++) {
                started.setProperty("arg." + i, args[i]);
            }
            started.setProperty("jvm", String.join("\n", ManagementFactory.getRuntimeMXBean().getInputArguments()));
            started.setProperty("cwd", System.getProperty("user.dir"));
            try (OutputStream out = Files.newOutputStream(Paths.get(report))) {
                started.store(out, null);
            }
        }

        String[] action = System.getenv().getOrDefault("FAKE_ENGINE_ACTION", "").split(" ", 2);
        switch (action[0]) {
            case "say":
                System.out.println("out: " + action[1]);
                System.err.println("err: " + action[1]);
                break;
            case "exit":
                System.exit(Integer.parseInt(action[1]));
                break;
            case "analysis":
                // As an engine at the end of a run made with --analyze: lists the run's files where the client said.
                String log = Paths.get(action[1], "maestro.log").toString();
                String listing = "{\"dir\":\"" + action[1].replace("\\", "\\\\") + "\",\"screenshots\":[],\"commands\":[],"
                    + "\"logs\":[\"" + log.replace("\\", "\\\\") + "\"]}";
                Files.write(Paths.get(System.getProperty("maestro.analysisFiles")), listing.getBytes(StandardCharsets.UTF_8));
                break;
            case "cat":
                System.in.transferTo(System.out);
                System.out.flush();
                break;
            case "wait":
                Runtime.getRuntime().addShutdownHook(new FakeEngine(action[1]));
                System.out.println("ready");
                Thread.sleep(Long.MAX_VALUE);
                break;
            default:
                break;
        }
    }

    private final String stoppedFile;

    private FakeEngine(String stoppedFile) {
        this.stoppedFile = stoppedFile;
    }

    /** As a shutdown hook: takes a moment, as an engine closing its session does, then leaves a mark. */
    @Override
    public void run() {
        try {
            Thread.sleep(500);
            Files.write(Paths.get(stoppedFile), "stopped".getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
