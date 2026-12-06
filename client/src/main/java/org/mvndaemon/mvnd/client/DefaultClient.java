/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.mvndaemon.mvnd.client;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.jline.terminal.spi.SystemStream;
import org.jline.terminal.spi.TerminalExt;
import org.jline.utils.AttributedString;
import org.jline.utils.AttributedStringBuilder;
import org.jline.utils.AttributedStyle;
import org.mvndaemon.mvnd.common.DaemonException;
import org.mvndaemon.mvnd.common.DaemonInfo;
import org.mvndaemon.mvnd.common.DaemonRegistry;
import org.mvndaemon.mvnd.common.Environment;
import org.mvndaemon.mvnd.common.Environment.Color;
import org.mvndaemon.mvnd.common.Message;
import org.mvndaemon.mvnd.common.Message.BuildException;
import org.mvndaemon.mvnd.common.Message.BuildFinished;
import org.mvndaemon.mvnd.common.OsUtils;
import org.mvndaemon.mvnd.common.TimeUtils;
import org.mvndaemon.mvnd.common.logging.ClientOutput;
import org.mvndaemon.mvnd.common.logging.TerminalOutput;
import org.mvndaemon.mvnd.logging.slf4j.MvndLoggerFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.bridge.SLF4JBridgeHandler;

import static org.mvndaemon.mvnd.client.DaemonParameters.LOG_EXTENSION;

public class DefaultClient implements Client {

    private static final Logger LOGGER = LoggerFactory.getLogger(DefaultClient.class);

    public static void main(String[] argv) throws Exception {
        final List<String> args = new ArrayList<>(Arrays.asList(argv));
        removeBlankArguments(args);

        // Log file
        Path logFile = null;
        String sLogFile = Environment.MAVEN_LOG_FILE.removeCommandLineOption(args);
        if (sLogFile != null) {
            if (sLogFile.isEmpty()) {
                throw new IllegalArgumentException("-l and --log-file need to be followed by a path");
            } else {
                logFile = Paths.get(sLogFile);
            }
        }

        // Diag
        if (Environment.DIAG.removeCommandLineOption(args) != null) {
            org.jline.terminal.impl.Diag.diag(System.out);
            return;
        }

        // Serial
        if (Environment.SERIAL.removeCommandLineOption(args) != null) {
            System.setProperty(Environment.SERIAL.getProperty(), Boolean.toString(true));
        }

        // Batch mode
        final boolean batchMode = Environment.MAVEN_BATCH_MODE.hasCommandLineOption(args)
                || Environment.COMPLETION.hasCommandLineOption(args);

        String userJdkJavaOpts = System.getenv(Environment.JDK_JAVA_OPTIONS.getEnvironmentVariable());
        if (userJdkJavaOpts != null) {
            Environment.JDK_JAVA_OPTIONS.addCommandLineOption(args, userJdkJavaOpts);
        }

        // System properties
        setSystemPropertiesFromCommandLine(args);

        if (LoggerFactory.getILoggerFactory() instanceof MvndLoggerFactory) {
            ((MvndLoggerFactory) LoggerFactory.getILoggerFactory()).reconfigure();
        }

        DaemonParameters parameters = new DaemonParameters();
        if (parameters.serial()) {
            System.setProperty(Environment.MVND_THREADS.getProperty(), Integer.toString(1));
            System.setProperty(Environment.MVND_BUILDER.getProperty(), "singlethreaded");
            System.setProperty(Environment.MVND_NO_BUFERING.getProperty(), Boolean.toString(true));
        }

        System.setProperty(
                Environment.MVND_HOME.getProperty(), parameters.mvndHome().toString());

        Path dir;
        if (Environment.MAVEN_FILE.hasCommandLineOption(args)) {
            dir = parameters.userDir().resolve(Environment.MAVEN_FILE.getCommandLineOption(args));
            if (Files.isRegularFile(dir)) {
                dir = dir.getParent();
            }
            dir = dir.normalize();
        } else {
            dir = parameters.userDir();
        }
        Path multiModuleProjectDirectory = parameters.multiModuleProjectDirectory(dir);
        System.setProperty(
                Environment.MAVEN_MULTIMODULE_PROJECT_DIRECTORY.getProperty(), multiModuleProjectDirectory.toString());
        Environment.MAVEN_MULTIMODULE_PROJECT_DIRECTORY.addCommandLineOption(
                args, multiModuleProjectDirectory.toString());

        // .mvn/jvm.config
        if (Files.isRegularFile(parameters.jvmConfigPath())) {
            try (Stream<String> jvmArgs = Files.lines(parameters.jvmConfigPath())) {
                String jvmArgsStr = jvmArgs.collect(Collectors.joining(" "));
                parameters = parameters.withJvmArgs(jvmArgsStr, false);
            }
        }

        // Install JUL -> SLF4j bridge
        SLF4JBridgeHandler.install();

        int exitCode = 0;
        boolean noBuffering = batchMode || parameters.noBuffering();
        try (TerminalOutput output = new TerminalOutput(noBuffering, parameters.rollingWindowSize(), logFile)) {
            try {
                // Color
                // We need to defer this part until the terminal is created
                Color styleColor = Color.of(Environment.MAVEN_COLOR.removeCommandLineOption(args))
                        .orElse(Color.auto);
                if (styleColor == Color.auto) {
                    /* Translate from auto to either always or never */
                    /* stdout is not a terminal e.g. when stdout is redirected to a file */
                    final boolean stdoutIsTerminal =
                            ((TerminalExt) output.getTerminal()).getProvider().isSystemStream(SystemStream.Output);
                    styleColor = (batchMode || logFile != null || !stdoutIsTerminal) ? Color.never : Color.always;
                }
                /* We cannot use Environment.addCommandLineOption() because that one would pass --color to the daemon
                 * and --color is not supported there yet. */
                args.add("-D" + Environment.MAVEN_COLOR.getProperty() + "=" + styleColor.name());

                final ExecutionResult result = new DefaultClient(parameters).execute(output, args);
                exitCode = result.getExitCode();
            } catch (DaemonException.InterruptedException e) {
                final AttributedStyle s = new AttributedStyle().bold().foreground(AttributedStyle.RED);
                String str = new AttributedString(System.lineSeparator() + "Canceled by user", s).toAnsi();
                output.accept(Message.err(str));
                exitCode = 130;
            }
        }
        System.exit(exitCode);
    }

    /**
     * Drops empty and blank arguments, like Maven does, so that e.g. an empty string passed by PowerShell is not
     * mistaken for a goal.
     */
    static void removeBlankArguments(List<String> args) {
        args.removeIf(arg -> arg.trim().isEmpty());
    }

    public static Map<String, String> setSystemPropertiesFromCommandLine(List<String> args) {
        final HashMap<String, String> prevState = new HashMap<>();
        final Iterator<String> iterator = args.iterator();
        boolean defineIsEmpty = false;
        while (iterator.hasNext()) {
            final String arg = iterator.next();
            String val =
                    Environment.MAVEN_DEFINE.removeCommandLineOption(new ArrayList<>(Collections.singletonList(arg)));
            /* not -D or --define and pre define is empty */
            if (val == null && defineIsEmpty) {
                defineIsEmpty = false;
                /* not all of Environment, use arg as pre define value */
                val = maybeDefineCommandLineOption(arg) ? arg : "";
            }
            if (val != null) {
                /* empty -D or --define, next arg is value */
                if (val.isEmpty() && iterator.hasNext()) {
                    defineIsEmpty = true;
                    continue;
                }
                if (val.isEmpty()) {
                    throw new IllegalArgumentException("Missing argument for option " + arg);
                }
                /* This needs to be done very early, otherwise various DaemonParameters do not work properly */
                final int eqPos = val.indexOf('=');
                if (eqPos >= 0) {
                    String k = val.substring(0, eqPos);
                    String v = val.substring(eqPos + 1);
                    String old = System.setProperty(k, v);
                    prevState.put(k, old);
                    LOGGER.trace("Setting system property {} to {}", k, v);
                } else {
                    String old = System.setProperty(val, "");
                    prevState.put(val, old);
                    LOGGER.trace("Setting system property {}", val);
                }
            }
        }
        return prevState;
    }

    private static boolean maybeDefineCommandLineOption(String arg) {
        // if arg maybe MAVEN_DEFINE value
        return EnumSet.allOf(Environment.class).stream()
                .filter(e -> e != Environment.MAVEN_DEFINE)
                .noneMatch(e -> e.hasCommandLineOption(Collections.singletonList(arg)));
    }

    private final DaemonParameters parameters;

    public DefaultClient(DaemonParameters parameters) {
        // Those options are needed in order to be able to set the environment correctly
        this.parameters = parameters.withJdkJavaOpts(
                "--add-opens java.base/java.io=ALL-UNNAMED "
                        + "--add-opens java.base/java.lang=ALL-UNNAMED "
                        + "--add-opens java.base/java.util=ALL-UNNAMED "
                        + "--add-opens java.base/sun.net.www.protocol.jar=ALL-UNNAMED "
                        + "--add-opens java.base/sun.nio.fs=ALL-UNNAMED",
                true);
    }

    /**
     * The environment forwarded to the daemon in the {@link Message.BuildRequest}. Defaults to the
     * client's own environment; overridable so tests can run hermetically (e.g. without inheriting
     * an ambient {@code MAVEN_ARGS}).
     */
    protected Map<String, String> buildRequestEnvironment() {
        return System.getenv();
    }

    @Override
    public ExecutionResult execute(ClientOutput output, List<String> argv) {
        LOGGER.debug("Starting client");

        final List<String> args = new ArrayList<>(argv);
        final String completionShell = Environment.COMPLETION.removeCommandLineOption(args);
        if (completionShell != null) {
            output.accept(Message.out(Completion.getCompletion(completionShell, parameters)));
            return DefaultResult.success(argv);
        }

        boolean version = Environment.MAVEN_VERSION.hasCommandLineOption(args);
        boolean showVersion = Environment.MAVEN_SHOW_VERSION.hasCommandLineOption(args);
        boolean verbose = Environment.MAVEN_VERBOSE.hasCommandLineOption(args);

        // Print version if needed
        if (version || showVersion || verbose) {
            // Print mvnd version
            BuildProperties buildProperties = BuildProperties.getInstance();
            final String mvndVersionString = "Apache Maven Daemon (mvnd) " + buildProperties.getVersion() + " "
                    + (Environment.isNative()
                            ? buildProperties.getOsName() + "-" + buildProperties.getOsArch() + " native client"
                            : "JVM client")
                    + " (" + buildProperties.getRevision() + ")";

            boolean isColored = !"never".equals(Environment.MAVEN_COLOR.getCommandLineOption(args));
            final String v = isColored
                    ? new AttributedStringBuilder()
                            .style(AttributedStyle.BOLD)
                            .append(mvndVersionString)
                            .toAnsi()
                    : mvndVersionString;
            output.accept(Message.log(v));
            // Print terminal information
            output.describeTerminal();
            if (version) {
                /*
                 * -v/--version always makes Maven itself print its own version and return without running a
                 * build, no matter what else is on the command line, so a daemon round trip could not add
                 * anything here. Skip connecting to (and possibly spawning) a daemon just to get that same
                 * answer back: the embedded Maven version is pinned at mvnd's own build time, so it does not
                 * need a live daemon to report it either.
                 */
                output.accept(Message.log("Apache Maven " + buildProperties.getMavenVersion() + " (embedded)"));
                output.accept(Message.log("Maven home: " + parameters.mvndHome()));
                return DefaultResult.success(argv);
            }
            /*
             * Do not return, rather pass -V/-X to the server so that the client module does not need to depend
             * on any Maven artifacts
             */
        }

        if (args.contains("-h") || args.contains("--help")) {
            output.accept(Message.log(String.join("\n",
                    "Interactive output controls:",
                    "  + / -  increase or decrease the log lines shown per module in the dynamic view",
                    "  Ctrl+B  toggle interleaved and per-module output",
                    "  Ctrl+L  redraw the output",
                    "  Ctrl+M  (or Enter) toggle full-build and per-module buffering")));
        }

        try (DaemonRegistry registry = new DaemonRegistry(parameters.registry())) {
            if (Environment.STATUS.removeCommandLineOption(args) != null) {
                final String template = "%8s  %7s  %24s  %7s  %5s  %23s  %s";
                output.accept(Message.out(String.format(
                        template, "ID", "PID", "Address", "Status", "RSS", "Last activity", "Java home")));
                for (DaemonInfo d : registry.getAll()) {
                    if (ProcessHandle.of(d.getPid()).isEmpty()) {
                        /* The process does not exist anymore - remove it from the registry */
                        registry.remove(d.getId());
                    } else {
                        output.accept(Message.out(String.format(
                                template,
                                d.getId(),
                                d.getPid(),
                                d.getAddress(),
                                d.getState(),
                                OsUtils.kbToHumanReadable(OsUtils.findProcessRssInKb(d.getPid())),
                                LocalDateTime.ofInstant(
                                        Instant.ofEpochMilli(Math.max(d.getLastIdle(), d.getLastBusy())),
                                        ZoneId.systemDefault()),
                                d.getJavaHome())));
                    }
                }
                return DefaultResult.success(argv);
            }
            if (Environment.STOP.removeCommandLineOption(args) != null) {
                DaemonInfo[] dis = registry.getAll().toArray(new DaemonInfo[0]);
                if (dis.length > 0) {
                    output.accept(Message.out("Stopping " + dis.length + " running daemons"));
                    for (DaemonInfo di : dis) {
                        try {
                            ProcessHandle.of(di.getPid()).ifPresent(ProcessHandle::destroyForcibly);
                        } catch (Exception t) {
                            System.out.println("Daemon " + di.getId() + ": " + t);
                        } finally {
                            registry.remove(di.getId());
                        }
                    }
                }
                return DefaultResult.success(argv);
            }
            if (Environment.PURGE.removeCommandLineOption(args) != null) {
                String result = purgeLogs(activeDaemons(registry));
                output.accept(Message.out(result != null ? result : "Nothing to purge"));
                return DefaultResult.success(argv);
            }

            List<String> mavenConfig = DaemonParameters.readMavenConfig(parameters.mavenConfigPath());
            addDefaultOption(Environment.MVND_THREADS, args, mavenConfig, parameters::threads);
            addDefaultOption(Environment.MVND_BUILDER, args, mavenConfig, parameters::builder);

            Optional<String> settings = Optional.ofNullable(Environment.MAVEN_SETTINGS.removeCommandLineOption(args))
                    .or(() -> Optional.ofNullable(parameters.settings()).map(Path::toString));
            settings.ifPresent(s -> Environment.MAVEN_SETTINGS.addCommandLineOption(args, s));

            Optional<String> repo = Optional.ofNullable(Environment.MAVEN_REPO_LOCAL.removeCommandLineOption(args))
                    .or(() -> Optional.ofNullable(parameters.mavenRepoLocal()).map(Path::toString));
            repo.ifPresent(r -> Environment.MAVEN_REPO_LOCAL.addCommandLineOption(args, r));

            if (Environment.MVND_DEBUG.removeCommandLineOption(args) != null) {
                System.setProperty(Environment.MVND_DEBUG.getProperty(), "true");
            }

            String width = Optional.ofNullable(Environment.MVND_TERMINAL_WIDTH.removeCommandLineOption(args))
                    .orElseGet(() -> {
                        int w = output.getTerminalWidth();
                        return Integer.toString(w > 0 ? Math.max(w, 80) : 120);
                    });
            Environment.MVND_TERMINAL_WIDTH.addCommandLineOption(args, width);

            if (parameters.property(Environment.MVND_DEBUG).asBoolean()) {
                if (Environment.MVND_KEEP_ALIVE.getCommandLineOption(args) == null) {
                    System.setProperty(Environment.MVND_KEEP_ALIVE.getProperty(), "1h");
                }
                if (Environment.MVND_CONNECT_TIMEOUT.getCommandLineOption(args) == null) {
                    System.setProperty(Environment.MVND_CONNECT_TIMEOUT.getProperty(), "1h");
                }
            }

            final DaemonConnector connector = new DaemonConnector(parameters, registry);
            try (DaemonClientConnection daemon = connector.connect(output)) {
                output.setDaemonId(daemon.getDaemon().getId());
                output.setDaemonDispatch(daemon::dispatch);
                output.setDaemonReceive(daemon::enqueue);

                daemon.dispatch(new Message.BuildRequest(
                        args,
                        parameters.userDir().toString(),
                        parameters.multiModuleProjectDirectory().toString(),
                        buildRequestEnvironment()));

                output.accept(Message.buildStatus(
                        "Connected to daemon " + daemon.getDaemon().getId() + ", scanning for projects..."));

                // We've sent the request, so it gives us a bit of time to purge the logs
                AtomicReference<String> purgeMessage = new AtomicReference<>();
                Set<String> activeDaemons = activeDaemons(registry);
                Thread purgeLog = new Thread(
                        () -> {
                            purgeMessage.set(purgeLogs(activeDaemons));
                        },
                        "Log purge");
                purgeLog.setDaemon(true);
                purgeLog.start();

                try {
                    while (true) {
                        final List<Message> messages = daemon.receive();
                        output.accept(messages);
                        for (Message m : messages) {
                            switch (m.getType()) {
                                case Message.CANCEL_BUILD:
                                    return new DefaultResult(
                                            argv, new InterruptedException("The build was canceled"), 130);
                                case Message.BUILD_EXCEPTION:
                                    final BuildException e = (BuildException) m;
                                    return new DefaultResult(
                                            argv,
                                            new Exception(e.getClassName() + ": " + e.getMessage() + "\n"
                                                    + e.getStackTrace()),
                                            1);
                                case Message.BUILD_FINISHED:
                                    return new DefaultResult(argv, null, ((BuildFinished) m).getExitCode());
                            }
                        }
                    }
                } finally {
                    String msg = purgeMessage.get();
                    if (msg != null) {
                        output.accept(Message.err(msg));
                    }
                }
            }
        }
    }

    /**
     * Passes {@code env} to the daemon. A value given on the command line is kept, one given in
     * {@code .mvn/maven.config} is left for Maven to read, and only otherwise is the default added.
     */
    static void addDefaultOption(
            Environment env, List<String> args, List<String> mavenConfig, Supplier<String> defaultValue) {
        String value = env.removeCommandLineOption(args);
        if (value != null) {
            env.addCommandLineOption(args, value);
        } else if (!env.hasCommandLineOption(mavenConfig)) {
            env.addCommandLineOption(args, defaultValue.get());
        }
    }

    private String purgeLogs(Set<String> activeDaemons) {
        return purgeLogs(parameters.daemonStorage(), parameters.purgeLogPeriod(), activeDaemons);
    }

    private static Set<String> activeDaemons(DaemonRegistry registry) {
        return registry.getAll().stream().map(DaemonInfo::getId).collect(Collectors.toSet());
    }

    /**
     * Deletes the old logs in {@code storage}, except those of the daemons in {@code activeDaemons}, whose log
     * files are still open.
     */
    static String purgeLogs(Path storage, Duration purgeLogPeriod, Set<String> activeDaemons) {
        if (!Files.isDirectory(storage) || !TimeUtils.isPositive(purgeLogPeriod)) {
            return null;
        }
        String date = DateTimeFormatter.ofPattern("yyyy-MM-dd")
                .withZone(ZoneId.systemDefault())
                .format(Instant.now());
        Path log = storage.resolve("purge-" + date + ".log");
        List<Path> deleted = new ArrayList<>();
        List<Throwable> exceptions = new ArrayList<>();
        FileTime limit = FileTime.from(Instant.now().minus(purgeLogPeriod));
        try (Stream<Path> storagePath = Files.list(storage)) {
            storagePath
                    .filter(p -> p.getFileName().toString().endsWith(LOG_EXTENSION))
                    .filter(p -> !log.equals(p))
                    .filter(p -> !isActiveDaemonLog(p, activeDaemons))
                    .filter(p -> {
                        try {
                            FileTime lmt = Files.getLastModifiedTime(p);
                            return lmt.compareTo(limit) < 0;
                        } catch (IOException e) {
                            exceptions.add(e);
                            return false;
                        }
                    })
                    .forEach(p -> {
                        try {
                            Files.delete(p);
                            deleted.add(p);
                        } catch (IOException e) {
                            exceptions.add(e);
                        }
                    });
        } catch (Exception e) {
            exceptions.add(e);
        }
        if (exceptions.isEmpty() && deleted.isEmpty()) {
            return null;
        }
        String logMessage;
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(
                log, StandardOpenOption.WRITE, StandardOpenOption.APPEND, StandardOpenOption.CREATE))) {
            w.printf("Purge executed at %s%n", Instant.now().toString());
            if (deleted.isEmpty()) {
                w.printf("No files deleted.%n");
            } else {
                w.printf("Deleted files:%n");
                for (Path p : deleted) {
                    w.printf("    %s%n", p.toString());
                }
            }
            if (!exceptions.isEmpty()) {
                w.printf("%d exception(s) occurred during the purge", exceptions.size());
                for (Throwable t : exceptions) {
                    t.printStackTrace(w);
                }
            }
            char[] buf = new char[80];
            Arrays.fill(buf, '=');
            w.printf("%s%n", new String(buf));
            logMessage = "log available in " + log.toString();
        } catch (IOException e) {
            logMessage = "an exception occurred when writing log to " + log.toString() + ": " + e.toString();
        }
        if (exceptions.isEmpty()) {
            return String.format("Purged %d log files (%s)", deleted.size(), logMessage);
        } else {
            return String.format(
                    "Purged %d log files with %d exceptions (%s)", deleted.size(), exceptions.size(), logMessage);
        }
    }

    private static boolean isActiveDaemonLog(Path p, Set<String> activeDaemons) {
        String name = p.getFileName().toString();
        if (!name.startsWith("daemon-")) {
            return false;
        }
        // daemon-<id>.log and daemon-<id>.out.log
        String id = name.substring("daemon-".length(), name.length() - LOG_EXTENSION.length());
        if (id.endsWith(".out")) {
            id = id.substring(0, id.length() - ".out".length());
        }
        return activeDaemons.contains(id);
    }

    private static class DefaultResult implements ExecutionResult {

        private final Exception exception;
        private final List<String> args;
        private final int exitCode;

        public static DefaultResult success(List<String> args) {
            return new DefaultResult(args, null, 0);
        }

        private DefaultResult(List<String> args, Exception exception, int exitCode) {
            this.args = args;
            this.exception = exception;
            this.exitCode = exitCode;
        }

        @Override
        public ExecutionResult assertSuccess() {
            if (exception != null) {
                throw new AssertionError(
                        ExecutionResult.appendCommand(new StringBuilder("Build failed: "), args)
                                .toString(),
                        exception);
            }
            if (exitCode != 0) {
                throw new AssertionError(
                        ExecutionResult.appendCommand(
                                        new StringBuilder("Build exited with non-zero exit code " + exitCode + ": "),
                                        args)
                                .toString(),
                        exception);
            }
            return this;
        }

        @Override
        public ExecutionResult assertFailure() {
            if (exception == null && exitCode == 0) {
                throw new AssertionError(
                        ExecutionResult.appendCommand(new StringBuilder("Build did not fail: "), args));
            }
            return this;
        }

        @Override
        public int getExitCode() {
            return exitCode;
        }

        @Override
        public boolean isSuccess() {
            return exception == null;
        }
    }
}
