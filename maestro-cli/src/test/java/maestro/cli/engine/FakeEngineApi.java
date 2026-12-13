package maestro.cli.engine;

import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.imageio.ImageIO;

/**
 * Stands in for an engine's API in the client's tests. It answers each method with something fixed, and writes
 * down what it was started with and asked. One class of plain Java, with no JSON library, so that a test can
 * pack it into a jar of its own.
 */
public class FakeEngineApi {

    private static final Pattern ID = Pattern.compile("\"id\":(\\d+)");
    private static final Pattern METHOD = Pattern.compile("\"method\":\"([a-z_]+)\"");
    private static final Pattern DEVICE = Pattern.compile("\"device\":\"([^\"]*)\"");
    private static final Set<String> CONNECTED = new HashSet<>();
    private static final Pattern FLOWS = Pattern.compile("\"flows\":\\[\"((?:[^\"\\\\]|\\\\.)*)\"");

    private static PrintStream out;

    public static void main(String[] args) throws Exception {
        String report = System.getenv("FAKE_ENGINE_REPORT");
        if (report != null) {
            Properties started = new Properties();
            started.setProperty("args", String.valueOf(args.length));
            for (int i = 0; i < args.length; i++) {
                started.setProperty("arg." + i, args[i]);
            }
            started.setProperty("cwd", System.getProperty("user.dir"));
            try (OutputStream file = Files.newOutputStream(Paths.get(report))) {
                started.store(file, null);
            }
        }

        out = new PrintStream(System.out, true, "UTF-8");
        // An engine is not expected to print anything but the API on stdout. A client has to cope when one does.
        say("Fake engine, ready when you are");

        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        String line;
        while ((line = in.readLine()) != null) {
            note("FAKE_ENGINE_REQUESTS", line + "\n");
            answer(line);
        }
        note("FAKE_ENGINE_STOPPED", "stdin closed\n");
    }

    private static void answer(String request) throws Exception {
        String id = find(ID, request);
        String method = find(METHOD, request);
        switch (method) {
            case "devices":
                // As an engine finds them: one that is not up comes before one that is.
                result(id, "{\"devices\":["
                    + "{\"device_id\":\"fake-2\",\"name\":\"Fake Tablet\",\"platform\":\"android\",\"type\":\"emulator\",\"connected\":false,\"model\":\"pixel_tablet\",\"os\":\"android-34\"},"
                    + "{\"device_id\":\"fake-1\",\"name\":\"Fake Phone\",\"platform\":\"android\",\"type\":\"emulator\",\"connected\":true,\"model\":\"pixel_6\",\"os\":\"android-33\"},"
                    + "{\"device_id\":\"fake-3\",\"name\":\"Fake Phone, newer\",\"platform\":\"android\",\"type\":\"emulator\",\"connected\":false,\"model\":\"pixel_6\",\"os\":\"android-35\"},"
                    + "{\"device_id\":\"fake-4\",\"name\":\"Fake Phone, unknown\",\"platform\":\"android\",\"type\":\"real\",\"connected\":false,\"model\":\"\",\"os\":\"\"},"
                    + "{\"device_id\":\"chromium\",\"name\":\"Chromium\",\"platform\":\"web\",\"type\":\"browser\",\"connected\":false,\"model\":\"chromium\",\"os\":\"default\"}]}");
                break;
            // Files are told apart by what they are called: this engine reads none of them.
            case "check_syntax":
                if (request.contains("unparseable")) {
                    error(id, "The flows could not be checked");
                } else {
                    String status = request.contains("missing") ? "unreadable" : request.contains("broken") ? "problems" : "clean";
                    result(id, "{\"output\":\"The fake engine's report\\n  on two lines, " + status + "\\n\",\"status\":\"" + status + "\"}");
                }
                break;
            case "hierarchy":
                if (request.contains("\"device\":\"missing\"")) {
                    error(id, "Failed to inspect screen: Device with id missing is not connected");
                } else {
                    result(id, "{\"hierarchy\":\"{\\\"elements\\\":[]}\"}");
                }
                break;
            case "screenshot":
                ByteArrayOutputStream png = new ByteArrayOutputStream();
                ImageIO.write(new BufferedImage(3000, 1500, BufferedImage.TYPE_INT_RGB), "png", png);
                result(id, "{\"png\":\"" + Base64.getEncoder().encodeToString(png.toByteArray()) + "\"}");
                break;
            case "run":
                run(id, request);
                break;
            // Flows are told apart by where they are: this engine reads none of them.
            case "plan":
                if (request.contains("unrunnable-flows")) {
                    error(id, "Flow inclusion pattern(s) did not match any Flow files");
                } else if (request.contains("other-app-flows") && request.contains("\"app_id\"")) {
                    error(id, "No flows in workspace match app ID");
                } else {
                    result(id, plan(Paths.get(text(find(FLOWS, request))), request));
                }
                break;
            case "slow":
                // Answers once the test lets it, by making the file it named in FAKE_ENGINE_RELEASE.
                new Thread(() -> {
                    try {
                        while (!Files.exists(Paths.get(System.getenv("FAKE_ENGINE_RELEASE")))) {
                            Thread.sleep(20);
                        }
                        result(id, "{\"slow\":true}");
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                }).start();
                break;
            case "exit":
                System.exit(3);
                break;
            default:
                error(id, "Unknown method: " + method);
                break;
        }
    }

    /**
     * Every flow is the same one: its configuration, a tap, and a flow it runs that goes back. Flows are told
     * apart by what they are called or hold, since this engine reads none of them: one with `failing` in it
     * fails at the tap, and one with `unreadable` in it cannot be read.
     */
    private static void run(String id, String request) {
        String device = find(DEVICE, request);
        if (device.equals("missing")) {
            error(id, "Failed to run flow: Device with id missing is not connected");
            return;
        }
        if (CONNECTED.add(device)) {
            String kind = device.equals("chromium") ? "\"platform\":\"web\",\"type\":\"browser\"" : "\"platform\":\"android\",\"type\":\"emulator\"";
            say("{\"event\":\"connected\",\"data\":{\"device_id\":\"" + device + "\"," + kind + "}}");
        }
        if (request.contains("unreadable")) {
            result(id, "{\"status\":\"failed\",\"duration_ms\":0,\"error\":{\"message\":\"Config Section Required\","
                + "\"detail\":\"> Config Section Required\\n\\nA flow starts with its configuration\"}}");
            return;
        }
        event(id, "flow", "{\"name\":\"Fake flow\",\"commands\":["
            + "{\"id\":\"1\",\"text\":\"Apply configuration\",\"hidden\":true},"
            + "{\"id\":\"2\",\"text\":\"Tap on Search\",\"yaml\":\"tapOn: Search\"},"
            + "{\"id\":\"3\",\"text\":\"Run flow\",\"yaml\":\"runFlow: back.yaml\",\"commands\":["
            + "{\"id\":\"4\",\"text\":\"Press back\",\"yaml\":\"back\"}]}]}");
        event(id, "command", "{\"id\":\"1\",\"status\":\"running\"}");
        event(id, "command", "{\"id\":\"1\",\"status\":\"completed\",\"duration_ms\":1}");
        event(id, "command", "{\"id\":\"2\",\"status\":\"running\"}");
        event(id, "command", "{\"id\":\"2\",\"text\":\"Tap on Search, the first\"}");
        if (request.contains("failing")) {
            event(id, "command", "{\"id\":\"2\",\"status\":\"failed\",\"error\":\"Element not found: Search\",\"duration_ms\":5}");
            result(id, "{\"status\":\"failed\",\"duration_ms\":7,\"error\":{\"message\":\"Element not found: Search\","
                + "\"detail\":\"Element not found: Search\\n\\nNothing on the screen reads Search\"}}");
            return;
        }
        event(id, "action", "{\"type\":\"tap\",\"status\":\"started\",\"point\":{\"x\":0.5,\"y\":0.25}}");
        event(id, "action", "{\"type\":\"tap\",\"status\":\"completed\",\"point\":{\"x\":0.5,\"y\":0.25}}");
        event(id, "command", "{\"id\":\"2\",\"status\":\"completed\",\"duration_ms\":5}");
        event(id, "command", "{\"id\":\"3\",\"status\":\"running\"}");
        event(id, "command", "{\"id\":\"4\",\"status\":\"running\"}");
        event(id, "command", "{\"id\":\"4\",\"status\":\"completed\",\"duration_ms\":1}");
        event(id, "command", "{\"id\":\"3\",\"status\":\"completed\",\"duration_ms\":2}");
        result(id, "{\"status\":\"passed\",\"duration_ms\":9}");
    }

    /**
     * Every file of the folder that was given is a flow, in one group, or the one file that was given is. A
     * flow is for a browser when it is somewhere called `browser-flows`, and the flows of somewhere called
     * `ordered-flows` end at the first that fails.
     */
    private static String plan(Path given, String request) throws Exception {
        Path root = Files.isDirectory(given) ? given : given.getParent();
        List<Path> files;
        if (Files.isDirectory(given)) {
            try (Stream<Path> walk = Files.walk(given)) {
                files = walk.filter(Files::isRegularFile).sorted().collect(Collectors.toList());
            }
        } else {
            files = Collections.singletonList(given);
        }
        String url = request.contains("browser-flows") ? ",\"url\":\"https://example.com\"" : "";
        String flows = files.stream()
            .map(file -> "{\"path\":\"" + json(file.toString()) + "\"" + url + "}")
            .collect(Collectors.joining(","));
        String plan = "{\"groups\":[{\"stop_on_failure\":" + request.contains("ordered-flows") + ",\"flows\":[" + flows + "]}]";
        if (request.contains("\"workspace\":true")) {
            plan += ",\"workspace\":{\"root\":\"" + json(root.toString()) + "\",\"files\":["
                + files.stream().map(file -> "\"" + json(file.toString()) + "\"").collect(Collectors.joining(","))
                + "],\"config\":\"flows:\\n  - '*'\\n\",\"env\":{\"FROM_ENGINE\":\"yes\"}}";
        }
        return plan + "}";
    }

    private static void result(String id, String result) {
        say("{\"id\":" + id + ",\"result\":" + result + "}");
    }

    /** Something a request is doing, said while it is carried out. */
    private static void event(String id, String name, String data) {
        say("{\"event\":\"" + name + "\",\"request\":" + id + ",\"data\":" + data + "}");
    }

    private static void error(String id, String message) {
        say("{\"id\":" + id + ",\"error\":{\"message\":\"" + message + "\"}}");
    }

    private static synchronized void say(String line) {
        out.println(line);
    }

    private static String find(Pattern pattern, String request) {
        Matcher matcher = pattern.matcher(request);
        return matcher.find() ? matcher.group(1) : "";
    }

    /** A path as it is, from how JSON writes it, and back. A path holds nothing else that JSON escapes. */
    private static String text(String json) {
        return json.replace("\\\\", "\\");
    }

    private static String json(String text) {
        return text.replace("\\", "\\\\");
    }

    private static void note(String variable, String text) throws Exception {
        String file = System.getenv(variable);
        if (file != null) {
            Files.write(Paths.get(file), text.getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        }
    }
}
