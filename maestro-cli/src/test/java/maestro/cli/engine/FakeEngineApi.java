package maestro.cli.engine;

import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Base64;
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
 * Stands in for an engine in the client's tests. It answers each method of the API with something fixed, and
 * writes down how it was started and what it was asked. One class of plain Java, with no JSON library, so that
 * a test can pack it into a jar of its own.
 *
 * A test with more than one engine gives each but the first a name, with `-Dfake.engine=3`. A named engine
 * writes to files of its own: the name is added to each file's name, as in `requests.txt.3`. It says its name
 * in the hierarchy it answers, and has a `syntax`.
 */
public class FakeEngineApi {

    private static final Pattern ID = Pattern.compile("\"id\":(\\d+)");
    private static final Pattern METHOD = Pattern.compile("\"method\":\"([a-z_]+)\"");
    private static final Pattern DEVICE = Pattern.compile("\"device\":\"([^\"]*)\"");
    private static final Set<String> CONNECTED = new HashSet<>();
    private static final Pattern FLOWS = Pattern.compile("\"flows\":\\[(.*?)\\](?=[,}])");
    private static final Pattern TEXT = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern FLOW = Pattern.compile("\"flow\":\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern RECORDING = Pattern.compile("\"recording\":\"((?:[^\"\\\\]|\\\\.)*)\"");

    /** Which engine this is, where a test has more than one. Empty for the one that has no name. */
    private static final String ENGINE = System.getProperty("fake.engine", "");

    private static PrintStream out;

    public static void main(String[] args) throws Exception {
        // The command start_device names to install a system image: it leaves the file that says it is there.
        if (args.length == 2 && args[0].equals("install")) {
            System.out.println("Installing the fake image");
            Files.createFile(Paths.get(args[1]));
            return;
        }

        String report = named(System.getenv("FAKE_ENGINE_REPORT"));
        if (report != null) {
            Properties started = new Properties();
            started.setProperty("args", String.valueOf(args.length));
            for (int i = 0; i < args.length; i++) {
                started.setProperty("arg." + i, args[i]);
            }
            started.setProperty("jvm", String.join("\n", ManagementFactory.getRuntimeMXBean().getInputArguments()));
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
                // As an engine finds them: one that is not up comes before one that is. FAKE_ENGINE_UP names
                // the devices that are up, where a test wants others than the one phone.
                String up = "," + (System.getenv("FAKE_ENGINE_UP") != null ? System.getenv("FAKE_ENGINE_UP") : "fake-1") + ",";
                result(id, "{\"devices\":["
                    + "{\"device_id\":\"fake-2\",\"name\":\"Fake Tablet\",\"platform\":\"android\",\"type\":\"emulator\",\"connected\":" + up.contains(",fake-2,") + ",\"model\":\"pixel_tablet\",\"os\":\"android-34\"},"
                    + "{\"device_id\":\"fake-1\",\"name\":\"Fake Phone\",\"platform\":\"android\",\"type\":\"emulator\",\"connected\":" + up.contains(",fake-1,") + ",\"model\":\"pixel_6\",\"os\":\"android-33\"},"
                    + "{\"device_id\":\"fake-3\",\"name\":\"Fake Phone, newer\",\"platform\":\"android\",\"type\":\"emulator\",\"connected\":false,\"model\":\"pixel_6\",\"os\":\"android-35\"},"
                    + "{\"device_id\":\"fake-4\",\"name\":\"Fake Phone, unknown\",\"platform\":\"android\",\"type\":\"real\",\"connected\":false,\"model\":\"\",\"os\":\"\"},"
                    // There is an iPhone only where a test says it is up.
                    + (up.contains(",fake-5,") ? "{\"device_id\":\"fake-5\",\"name\":\"Fake iPhone\",\"platform\":\"ios\",\"type\":\"simulator\",\"connected\":true,\"model\":\"iPhone-16\",\"os\":\"iOS-18-2\"}," : "")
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
                    error(id, "Device with id missing is not connected");
                } else if (request.contains("\"format\":\"csv\"")) {
                    result(id, "{\"hierarchy\":\"element_num,depth,attributes,parent_num\\n0,0,\\\"\\\",\\n\"}");
                } else if (!ENGINE.isEmpty()) {
                    result(id, "{\"hierarchy\":\"{\\\"elements\\\":[],\\\"engine\\\":" + ENGINE + "}\"}");
                } else {
                    result(id, "{\"hierarchy\":\"{\\\"elements\\\":[]}\"}");
                }
                break;
            case "syntax":
                if (ENGINE.isEmpty()) {
                    error(id, "Unknown method: " + method);
                } else {
                    result(id, "{\"syntax\":\"The syntax of fake engine " + ENGINE + "\"}");
                }
                break;
            case "query":
                if (request.contains("\"device\":\"missing\"")) {
                    error(id, "Device with id missing is not connected");
                } else if (request.contains("\"text\":\"Nothing\"")) {
                    result(id, "{\"elements\":[]}");
                } else {
                    result(id, "{\"elements\":[{\"attributes\":{\"text\":\"Search\"},\"children\":[],\"clickable\":true,\"enabled\":null},"
                        + "{\"attributes\":{},\"children\":[{\"attributes\":{\"resource-id\":\"search\"},\"children\":[]}]}]}");
                }
                break;
            case "screenshot":
                ByteArrayOutputStream png = new ByteArrayOutputStream();
                ImageIO.write(new BufferedImage(3000, 1500, BufferedImage.TYPE_INT_RGB), "png", png);
                result(id, "{\"image\":\"" + Base64.getEncoder().encodeToString(png.toByteArray()) + "\"}");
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
                    result(id, plan(request));
                }
                break;
            case "start_device":
                startDevice(id, request);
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
     * A device that is named comes up as it is called, and one that is asked for by its kind as `fake-9`.
     * `fake-4` cannot be started. A device with Android 99 takes a system image, which is installed once the
     * file FAKE_ENGINE_IMAGE names is there: the command this answers makes it.
     */
    private static void startDevice(String id, String request) {
        String device = find(DEVICE, request);
        String image = System.getenv("FAKE_ENGINE_IMAGE");
        if (request.contains("android-99") && (image == null || !Files.exists(Paths.get(image)))) {
            String java = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
            result(id, "{\"missing\":{\"system_image\":\"system-images;android-99;google_apis;x86_64\",\"install\":["
                + "\"" + json(java) + "\",\"-classpath\",\"" + json(System.getProperty("java.class.path")) + "\","
                + "\"" + FakeEngineApi.class.getName() + "\",\"install\",\"" + json(image == null ? "nowhere/at/all" : image) + "\"]}}");
        } else if (device.equals("fake-4")) {
            error(id, "Unable to start device: fake-4");
        } else {
            result(id, "{\"device_id\":\"" + (device.isEmpty() ? "fake-9" : device) + "\"}");
        }
    }

    /**
     * Every flow is the same one: its configuration, a tap, and a flow it runs that goes back. Flows are told
     * apart by what they are called or hold, since this engine reads none of them: one with `failing` in it
     * fails at the tap, one with `crashing` in it stops there for a reason that is not the tap's, one with
     * `unreadable` in it cannot be read, and one with `waiting` in it starts and then waits for the test.
     */
    private static void run(String id, String request) {
        String device = find(DEVICE, request);
        if (device.equals("missing")) {
            error(id, "Device with id missing is not connected");
            return;
        }
        if (CONNECTED.add(device)) {
            String kind = device.equals("chromium") ? "\"platform\":\"web\",\"type\":\"browser\"" : "\"platform\":\"android\",\"type\":\"emulator\"";
            say("{\"event\":\"connected\",\"data\":{\"device_id\":\"" + device + "\"," + kind + "}}");
        }
        if (request.contains("unreadable")) {
            result(id, "{\"status\":\"failed\",\"duration_ms\":0,\"error\":{\"message\":\"Config Section Required\","
                + "\"detail\":\"> Config Section Required\\n\\n  A flow starts with its configuration\"}}");
            return;
        }
        event(id, "flow", "{\"name\":\"" + name(find(FLOW, request)) + "\",\"commands\":["
            + "{\"id\":\"1\",\"text\":\"Apply configuration\",\"hidden\":true},"
            + "{\"id\":\"2\",\"text\":\"Tap on Search\",\"yaml\":\"tapOn: Search\"},"
            + "{\"id\":\"3\",\"text\":\"Run flow\",\"yaml\":\"runFlow: back.yaml\",\"commands\":["
            + "{\"id\":\"4\",\"text\":\"Press back\",\"yaml\":\"back\"}]}]}");
        if (request.contains("waiting") && System.getenv("FAKE_ENGINE_RELEASE") != null) {
            // Goes on once the test lets it, by making the file it named. Until then the engine can be told to stop.
            Thread rest = new Thread(() -> {
                try {
                    while (!Files.exists(Paths.get(System.getenv("FAKE_ENGINE_RELEASE")))) {
                        Thread.sleep(20);
                    }
                    commands(id, request);
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            });
            rest.setDaemon(true);
            rest.start();
            return;
        }
        commands(id, request);
    }

    /**
     * What a run answers besides how it went, when it was asked to record the screen: the recording the test
     * made, FAKE_ENGINE_RECORDING, is by then in the file the request named, and began as the run did.
     */
    private static String recording(String request, long startedAt) {
        String file = find(RECORDING, request);
        if (file.isEmpty()) {
            return "";
        }
        String recorded = System.getenv("FAKE_ENGINE_RECORDING");
        if (recorded == null) {
            return "";
        }
        try {
            Files.copy(Paths.get(recorded), Paths.get(text(file)), StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return ",\"recording\":{\"started_at\":" + startedAt + ",\"duration_ms\":" + (System.currentTimeMillis() - startedAt) + "}";
    }

    private static void commands(String id, String request) {
        long startedAt = System.currentTimeMillis();
        // What an engine runs besides the commands of the flow, it did not list with them.
        event(id, "command", "{\"id\":\"5\",\"text\":\"Define variables\",\"hidden\":true,\"status\":\"running\"}");
        event(id, "command", "{\"id\":\"5\",\"status\":\"completed\",\"duration_ms\":0}");
        event(id, "command", "{\"id\":\"1\",\"status\":\"running\"}");
        event(id, "command", "{\"id\":\"1\",\"status\":\"completed\",\"duration_ms\":1}");
        event(id, "command", "{\"id\":\"2\",\"status\":\"running\"}");
        event(id, "command", "{\"id\":\"2\",\"text\":\"Tap on Search, the first\"}");
        if (request.contains("failing")) {
            event(id, "command", "{\"id\":\"2\",\"status\":\"failed\",\"error\":\"Element not found: Search\",\"duration_ms\":5}");
            result(id, "{\"status\":\"failed\",\"duration_ms\":7,\"error\":{\"message\":\"Element not found: Search\","
                + "\"command\":\"2\",\"hint\":\"Nothing on the screen reads Search\"}" + recording(request, startedAt) + "}");
            return;
        }
        if (request.contains("crashing")) {
            result(id, "{\"status\":\"failed\",\"duration_ms\":7,\"error\":{\"message\":\"TypeError: no such thing\","
                + "\"detail\":\"TypeError: no such thing\\n\\tat a script\"}}");
            return;
        }
        event(id, "action", "{\"type\":\"tap\",\"status\":\"started\",\"point\":{\"x\":0.5,\"y\":0.25}}");
        event(id, "action", "{\"type\":\"tap\",\"status\":\"completed\",\"point\":{\"x\":0.5,\"y\":0.25}}");
        event(id, "command", "{\"id\":\"2\",\"status\":\"completed\",\"duration_ms\":5}");
        event(id, "command", "{\"id\":\"3\",\"status\":\"running\"}");
        event(id, "command", "{\"id\":\"4\",\"status\":\"running\"}");
        event(id, "command", "{\"id\":\"4\",\"status\":\"completed\",\"duration_ms\":1}");
        event(id, "command", "{\"id\":\"3\",\"status\":\"completed\",\"duration_ms\":2}");
        result(id, "{\"status\":\"passed\",\"duration_ms\":9" + recording(request, startedAt) + "}");
    }

    /** A flow goes by the name of its file, in capitals: a name of its own, as a flow may declare one. */
    private static String name(String file) {
        if (file.isEmpty()) {
            return "Fake flow";
        }
        return Paths.get(text(file)).getFileName().toString().replaceAll("\\.[a-z]+$", "").toUpperCase();
    }

    /**
     * Every file of a folder that was given is a flow, and so is a file that was given, all in one group. A
     * flow is for a browser when it is somewhere called `browser-flows`. The flows of somewhere called
     * `ordered-flows` run in order and end at the first that fails, and so do those of `partly-ordered-flows`
     * whose names start with `first`, which the others come after as a group of their own.
     */
    private static String plan(String request) throws Exception {
        List<Path> files = new ArrayList<>();
        Path root = null;
        Matcher given = TEXT.matcher(find(FLOWS, request));
        while (given.find()) {
            Path path = Paths.get(text(given.group(1)));
            if (root == null) {
                root = Files.isDirectory(path) ? path : path.getParent();
            }
            if (Files.isDirectory(path)) {
                try (Stream<Path> walk = Files.walk(path)) {
                    files.addAll(walk.filter(Files::isRegularFile).sorted().collect(Collectors.toList()));
                }
            } else {
                files.add(path);
            }
        }
        boolean ordered = request.contains("/ordered-flows") || request.contains("\\\\ordered-flows");
        String plan;
        if (request.contains("partly-ordered-flows")) {
            List<Path> first = files.stream().filter(file -> file.getFileName().toString().startsWith("first")).collect(Collectors.toList());
            List<Path> rest = files.stream().filter(file -> !file.getFileName().toString().startsWith("first")).collect(Collectors.toList());
            plan = "{\"groups\":[{\"ordered\":true,\"stop_on_failure\":true,\"flows\":[" + flows(first, request) + "]}"
                + (rest.isEmpty() ? "" : ",{\"ordered\":false,\"stop_on_failure\":false,\"flows\":[" + flows(rest, request) + "]}") + "]";
        } else {
            plan = "{\"groups\":[{\"ordered\":" + ordered + ",\"stop_on_failure\":" + ordered + ",\"flows\":[" + flows(files, request) + "]}]";
        }
        if (request.contains("configured-flows")) {
            plan += ",\"output_dir\":\"results\",\"options\":{\"from_plan\":true}";
        }
        if (request.contains("\"workspace\":true")) {
            plan += ",\"workspace\":{\"root\":\"" + json(root.toString()) + "\",\"files\":["
                + files.stream().map(file -> "\"" + json(file.toString()) + "\"").collect(Collectors.joining(","))
                + "],\"config\":\"flows:\\n  - '*'\\n\",\"env\":{\"FROM_ENGINE\":\"yes\"}}";
        }
        return plan + "}";
    }

    private static String flows(List<Path> files, String request) {
        String url = request.contains("browser-flows") ? ",\"url\":\"https://example.com\"" : "";
        return files.stream()
            .map(file -> "{\"path\":\"" + json(file.toString()) + "\",\"name\":\"" + name(json(file.toString())) + "\"" + url
                + (file.toString().contains("tagged") ? ",\"tags\":[\"smoke\"],\"properties\":{\"owner\":\"accounts\"}" : "") + "}")
            .collect(Collectors.joining(","));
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

    /** The file a named engine writes to in place of [file]. */
    private static String named(String file) {
        return file == null || ENGINE.isEmpty() ? file : file + "." + ENGINE;
    }

    private static void note(String variable, String text) throws Exception {
        String file = named(System.getenv(variable));
        if (file != null) {
            Files.write(Paths.get(file), text.getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        }
    }
}
