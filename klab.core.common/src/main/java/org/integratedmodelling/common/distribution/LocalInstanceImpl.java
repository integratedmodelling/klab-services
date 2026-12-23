package org.integratedmodelling.common.distribution;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.commons.exec.CommandLine;
import org.apache.commons.exec.DefaultExecuteResultHandler;
import org.apache.commons.exec.DefaultExecutor;
import org.apache.commons.exec.ExecuteException;
import org.apache.commons.exec.ExecuteStreamHandler;
import org.apache.commons.exec.ExecuteWatchdog;
import org.apache.commons.exec.PumpStreamHandler;
import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.klab.api.configuration.Setting;
import org.integratedmodelling.klab.api.configuration.Settings;
import org.integratedmodelling.klab.api.engine.StartupOptions;
import org.integratedmodelling.klab.api.engine.distribution.Distribution;
import org.integratedmodelling.klab.api.engine.distribution.LocalInstance;
import org.integratedmodelling.klab.api.engine.distribution.Stack;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalArgumentException;

/** Common implementation of {@link LocalInstance} for all products. */
public abstract class LocalInstanceImpl implements LocalInstance {

  /** Additional JVM arguments for the local instance of each service. TODO expose in settings. */
  protected static final String[] RESOURCES_SERVICE_JVM_ARGUMENTS = {};

  protected static final String[] REASONER_SERVICE_JVM_ARGUMENTS = {
    // TODO remove after authority sync is debugged
//    "-Dklab.reasoner.traceCandidate=true"
  };
  protected static final String[] RESOLVER_SERVICE_JVM_ARGUMENTS = {};
  protected static final String[] RUNTIME_SERVICE_JVM_ARGUMENTS = {
//          "-Dklab.diagnostics.submissionOutcome=true"
  };
  protected static final String[] LANGUAGE_SERVER_JVM_ARGUMENTS = {};
  protected static final String[] DATABASE_SERVER_JVM_ARGUMENTS = {};
  protected static final String[] AMQP_BROKER_JVM_ARGUMENTS = {};

  private final Distribution.Product product;
  private final Settings settings;
  private final File pidFile;
  protected final Stack.Tag tag;

  protected AtomicReference<Status> status = new AtomicReference<>(Status.UNKNOWN);
  protected AtomicBoolean stopRequested = new AtomicBoolean(false);
  protected DefaultExecutor executor;
  protected ExecuteWatchdog watchdog;
  protected ExecuteStreamHandler streamHandler;
  protected boolean customStreamHandler;
  protected Process process;
  protected OutputStream outputStream;
  protected InputStream inputStream;
  protected Long pid;
  protected Long processStartMillis;
  protected final Map<String, String> environmentOverrides = new ConcurrentHashMap<>();

  /**
   * Subclasses must implement this to provide the command line to launch the product.
   *
   * @param product
   * @param settings
   * @return
   */
  protected abstract CommandLine getCommandLine(Distribution.Product product, Settings settings);

  /**
   * Returns the hard-coded JVM arguments configured for the given local product.
   *
   * <p>The arrays are intentionally empty by default and can be changed independently when a
   * service needs additional JVM options.
   */
  protected String[] getAdditionalJvmArguments(Distribution.Product product) {
    return switch (product.getType()) {
      case RESOURCES_SERVICE -> RESOURCES_SERVICE_JVM_ARGUMENTS;
      case REASONER_SERVICE -> REASONER_SERVICE_JVM_ARGUMENTS;
      case RESOLVER_SERVICE -> RESOLVER_SERVICE_JVM_ARGUMENTS;
      case RUNTIME_SERVICE -> RUNTIME_SERVICE_JVM_ARGUMENTS;
      case LANGUAGE_SERVER -> LANGUAGE_SERVER_JVM_ARGUMENTS;
      case DATABASE_SERVER -> DATABASE_SERVER_JVM_ARGUMENTS;
      case AMQP_BROKER -> AMQP_BROKER_JVM_ARGUMENTS;
      case CLI -> new String[0];
    };
  }

  public LocalInstanceImpl(Distribution.Product product, Settings settings, Stack.Tag tag) {
    this.product = product;
    this.settings = settings;
    this.tag = tag;

    if (product == null || product.getLocalPath() == null) {
      throw new KlabIllegalArgumentException("product must be non-null and have a local path");
    }

    File runDirectory = settings.get(Setting.RUN_DIRECTORY, File.class);
    if (runDirectory == null) {
      // Fallback to WORK_DIRECTORY/run if RUN_DIRECTORY is not set
      File workDir = settings.get(Setting.WORK_DIRECTORY, File.class);
      runDirectory = new File(workDir, "run");
    }

    if (!runDirectory.exists()) {
      runDirectory.mkdirs();
    }
    this.pidFile = new File(runDirectory, product.getType().getId() + ".pid");

    initializeState();
  }

  private void initializeState() {
    if (pidFile.exists()) {
      try {
        String content = Files.readString(pidFile.toPath(), StandardCharsets.UTF_8).trim();
        if (!content.isEmpty()) {
          String[] parts = content.split(":");
          long savedPid = Long.parseLong(parts[0]);
          String savedType = parts.length > 1 ? parts[1] : null;
          Long savedStartMillis = parts.length > 2 ? Long.parseLong(parts[2]) : null;

          if (isPersistedProcess(savedPid, savedType, savedStartMillis)) {
            this.pid = savedPid;
            this.processStartMillis = savedStartMillis;
            this.status.set(Status.RUNNING);
            monitorAlreadyRunningProcess(savedPid);
            Logging.INSTANCE.info(
                "Connected to already running " + product.getType().getId() + " with PID " + pid);
            return;
          } else {
            Logging.INSTANCE.warn(
                "Found stale or unverifiable PID file for "
                    + product.getType().getId()
                    + ", process "
                    + savedPid);
            Files.deleteIfExists(pidFile.toPath());
          }
        }
      } catch (IOException | NumberFormatException e) {
        Logging.INSTANCE.error(
            "Error reading PID file for " + product.getType().getId() + ": " + e.getMessage());
        try {
          Files.deleteIfExists(pidFile.toPath());
        } catch (IOException deletionError) {
          Logging.INSTANCE.error(
              "Error deleting invalid PID file for "
                  + product.getType().getId()
                  + ": "
                  + deletionError.getMessage());
        }
      }
    }
    this.status.set(Status.STOPPED);
  }

  private void monitorAlreadyRunningProcess(long pid) {
    ProcessHandle.of(pid)
        .ifPresent(
            ph -> {
              ph.onExit()
                  .thenAccept(
                      p -> {
                        if (this.pid != null && this.pid.equals(p.pid())) {
                          markStopped();
                        }
                      });
            });
  }

  private boolean isPersistedProcess(long savedPid, String savedType, Long savedStartMillis) {
    if (!product.getType().getId().equals(savedType) || savedStartMillis == null) {
      return false;
    }
    return isSameProcess(savedPid, savedStartMillis);
  }

  /** Check PID records written by this launcher, including instances from another client. */
  public static boolean hasRunningServices(File runDirectory) throws IOException {
    return !runningServices(runDirectory).isEmpty();
  }

  /** Identify service products with a live process verified against the launcher's PID record. */
  public static EnumSet<Distribution.Product.Type> runningServices(File runDirectory) throws IOException {
    var running = EnumSet.noneOf(Distribution.Product.Type.class);
    for (var type : Distribution.Product.Type.values()) {
      if (!type.isService()) {
        continue;
      }
      if (runningServiceStart(runDirectory, type).isPresent()) running.add(type);
    }
    return running;
  }

  /** Launch time in epoch milliseconds, verified against the live process to reject stale PIDs. */
  public static OptionalLong runningServiceStart(File runDirectory, Distribution.Product.Type type)
      throws IOException {
    if (!type.isService()) return OptionalLong.empty();
    var pidFile = runDirectory.toPath().resolve(type.getId() + ".pid");
    try {
      var fields = Files.readString(pidFile, StandardCharsets.UTF_8).trim().split(":");
      if (fields.length == 3 && type.getId().equals(fields[1])) {
        long start = Long.parseLong(fields[2]);
        if (isSameProcess(Long.parseLong(fields[0]), start)) return OptionalLong.of(start);
      }
    } catch (java.nio.file.NoSuchFileException | NumberFormatException ignored) {
      // A stopped process can remove the file while the check is running.
    }
    return OptionalLong.empty();
  }

  private static boolean isSameProcess(long expectedPid, Long expectedStartMillis) {
    if (expectedStartMillis == null || expectedStartMillis < 0) {
      return false;
    }
    return ProcessHandle.of(expectedPid)
        .filter(ProcessHandle::isAlive)
        .flatMap(handle -> handle.info().startInstant())
        .map(start -> start.toEpochMilli() == expectedStartMillis)
        .orElse(false);
  }

  @Override
  public Distribution.Product getProduct() {
    return product;
  }

  public void setEnvironmentOverride(String key, String value) {
    if (key == null || key.isBlank()) {
      return;
    }
    if (value == null) {
      environmentOverrides.remove(key);
    } else {
      environmentOverrides.put(key, value);
    }
  }

  @Override
  public Status getStatus() {
    return status.get();
  }

  @Override
  public synchronized boolean isAlive() {
    if (process != null && process.isAlive()) {
      return true;
    }
    return pid != null && isSameProcess(pid, processStartMillis);
  }

  /**
   * Set the stream handler to use for the launched process. If not set, a default {@link
   * PumpStreamHandler} will be used.
   *
   * @param streamHandler
   */
  public void setStreamHandler(ExecuteStreamHandler streamHandler) {
    this.streamHandler = streamHandler;
    this.customStreamHandler = streamHandler != null;
  }

  @Override
  public boolean forceRestart(Option... options) {
    stop();
    waitForStop();
    return start(options);
  }

  @Override
  public synchronized boolean start(Option... options) {

    if (status.get() == Status.RUNNING) {
      return true;
    }
    if (status.get() == Status.WAITING) {
      return false;
    }

    CommandLine commandLine = getCommandLine(product, settings);
    if (commandLine == null) {
      return false;
    }
    stopRequested.set(false);

    EnumSet<Option> startOptions = EnumSet.noneOf(Option.class);
    if (options != null) {
      for (Option option : options) {
        if (option != null) {
          startOptions.add(option);
        }
      }
    }

    if (startOptions.contains(Option.DETACHED)) {
      if (startOptions.size() != 1 || customStreamHandler) {
        throw new IllegalArgumentException("Detached products cannot expose process streams");
      }
      return startDetached(commandLine);
    }

    boolean provideOutputStream = startOptions.contains(Option.PROVIDE_OUTPUT_STREAM);
    boolean provideInputStream = startOptions.contains(Option.PROVIDE_INPUT_STREAM);

    executor =
        new DefaultExecutor() {
          @Override
          protected Process launch(
              CommandLine command, Map<String, String> env, File workingDirectory)
              throws IOException {
            process = super.launch(command, env, workingDirectory);
            pid = process.pid();
            if (provideOutputStream) {
              outputStream = process.getOutputStream();
            }
            if (provideInputStream) {
              inputStream = process.getInputStream();
            }
            persistState(pid);
            return process;
          }
        };

    watchdog = new ExecuteWatchdog(ExecuteWatchdog.INFINITE_TIMEOUT);
    executor.setWatchdog(watchdog);
    executor.setWorkingDirectory(product.getLocalPath());
    if (!customStreamHandler) {
      streamHandler = new LocalStreamHandler(provideInputStream, provideOutputStream);
    }
    executor.setStreamHandler(streamHandler);

    DefaultExecuteResultHandler resultHandler =
        new DefaultExecuteResultHandler() {
          @Override
          public void onProcessComplete(int exitValue) {
            super.onProcessComplete(exitValue);
            markStopped();
          }

          @Override
          public void onProcessFailed(ExecuteException e) {
            super.onProcessFailed(e);
            if (stopRequested.get()) {
              markStopped();
            } else {
              markError();
            }
          }
        };

    try {
      if (environmentOverrides.isEmpty()) {
        executor.execute(commandLine, resultHandler);
      } else {
        Map<String, String> environment = new HashMap<>(System.getenv());
        environment.putAll(environmentOverrides);
        executor.execute(commandLine, environment, resultHandler);
      }
      this.status.set(Status.RUNNING);
      return true;
    } catch (IOException e) {
      Logging.INSTANCE.error(
          "Failed to start " + product.getType().getId() + ": " + e.getMessage());
      this.status.set(Status.ERROR);
      return false;
    }
  }

  private boolean startDetached(CommandLine command) {
    var arguments = new ArrayList<String>();
    arguments.add(command.getExecutable());
    for (var argument : command.getArguments()) {
      // Commons Exec may have quoted an argument for its platform launcher.
      if (argument.length() > 1
          && (argument.charAt(0) == '"' || argument.charAt(0) == '\'')
          && argument.charAt(0) == argument.charAt(argument.length() - 1)) {
        argument = argument.substring(1, argument.length() - 1);
      }
      arguments.add(argument);
    }
    var builder = new ProcessBuilder(arguments)
        .directory(product.getLocalPath())
        .redirectErrorStream(true)
        .redirectOutput(ProcessBuilder.Redirect.appendTo(
            new File(pidFile.getParentFile(), product.getType().getId() + ".log")));
    builder.environment().putAll(environmentOverrides);
    try {
      process = builder.start();
      pid = process.pid();
      if (!persistState(pid)) throw new IOException("Cannot record the detached process ID");
      status.set(Status.RUNNING);
      var started = process;
      started.onExit().thenAccept(exited -> {
        synchronized (this) {
          if (process != exited) return;
          if (stopRequested.get() || exited.exitValue() == 0) {
            markStopped();
          } else {
            markError();
          }
        }
      });
      // These products do not consume input. Close the pipe before the launcher exits.
      process.getOutputStream().close();
      return true;
    } catch (IOException failure) {
      if (process != null) process.destroy();
      markError();
      Logging.INSTANCE.error("Failed to start " + product.getType().getId() + ": " + failure.getMessage());
      return false;
    }
  }

  private boolean persistState(long pid) {
    try {
      var startMillis =
          ProcessHandle.of(pid)
              .flatMap(handle -> handle.info().startInstant())
              .map(start -> start.toEpochMilli())
              .orElse(-1L);
      this.processStartMillis = startMillis;
      String data = pid + ":" + product.getType().getId() + ":" + startMillis;
      Files.writeString(pidFile.toPath(), data, StandardCharsets.UTF_8);
      return true;
    } catch (IOException e) {
      Logging.INSTANCE.error("Failed to save PID file: " + e.getMessage());
      return false;
    }
  }

  private void cleanupState() {
    try {
      Files.deleteIfExists(pidFile.toPath());
    } catch (IOException e) {
      Logging.INSTANCE.error("Failed to delete PID file: " + e.getMessage());
    }
    this.pid = null;
    this.processStartMillis = null;
    this.inputStream = null;
    this.outputStream = null;
  }

  @Override
  public synchronized boolean stop() {
    if (watchdog != null) {
      stopRequested.set(true);
      status.set(Status.WAITING);
      if (pid != null) {
        monitorAlreadyRunningProcess(pid);
      }
      watchdog.destroyProcess();
      watchdog = null;
      executor = null;
      process = null;
      inputStream = null;
      outputStream = null;
      return true;
    }
    if (pid != null) {
      var stoppedPid = pid;
      var processHandle = ProcessHandle.of(stoppedPid);
      if (processHandle.isPresent() && isSameProcess(stoppedPid, processStartMillis)) {
        stopRequested.set(true);
        status.set(Status.WAITING);
        monitorAlreadyRunningProcess(stoppedPid);
        if (!processHandle.get().destroy()) {
          processHandle.get().destroyForcibly();
        }
      } else {
        markStopped();
      }
      process = null;
      inputStream = null;
      outputStream = null;
      return true;
    }
    return false;
  }

  private void waitForStop() {
    long deadline = System.currentTimeMillis() + 10000;
    while (status.get() == Status.WAITING && System.currentTimeMillis() < deadline) {
      try {
        Thread.sleep(100);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
      }
    }
  }

  private synchronized void markStopped() {
    stopRequested.set(false);
    status.set(Status.STOPPED);
    cleanupState();
    watchdog = null;
    executor = null;
    process = null;
  }

  private synchronized void markError() {
    stopRequested.set(false);
    status.set(Status.ERROR);
    cleanupState();
    watchdog = null;
    executor = null;
    process = null;
  }

  @Override
  public OutputStream getOutputStream() {
    return process != null ? outputStream : null;
  }

  @Override
  public InputStream getInputStream() {
    return process != null ? inputStream : null;
  }

  @Override
  public StartupOptions getSettings() {
    return null;
  }

  @Override
  public Stack.Tag getTag() {
    return tag;
  }

  /** Default stream handler that only drains streams that are not exposed through start options. */
  private static class LocalStreamHandler implements ExecuteStreamHandler {

    private final boolean exposeStdout;
    private final boolean exposeStdin;
    private InputStream processOutputStream;
    private InputStream processErrorStream;
    private OutputStream processInputStream;
    private Thread stdoutThread;
    private Thread stderrThread;

    private LocalStreamHandler(boolean exposeStdout, boolean exposeStdin) {
      this.exposeStdout = exposeStdout;
      this.exposeStdin = exposeStdin;
    }

    @Override
    public void setProcessInputStream(OutputStream os) {
      this.processInputStream = os;
    }

    @Override
    public void setProcessOutputStream(InputStream is) {
      this.processOutputStream = is;
    }

    @Override
    public void setProcessErrorStream(InputStream is) {
      this.processErrorStream = is;
    }

    @Override
    public void start() throws IOException {
      if (!exposeStdout && processOutputStream != null) {
        stdoutThread = createDrainer(processOutputStream);
        stdoutThread.start();
      }
      if (processErrorStream != null) {
        stderrThread = createDrainer(processErrorStream);
        stderrThread.start();
      }
      if (!exposeStdin && processInputStream != null) {
        processInputStream.close();
      }
    }

    @Override
    public void stop() throws IOException {
      join(stdoutThread);
      join(stderrThread);
    }

    private static Thread createDrainer(InputStream input) {
      Thread thread =
          new Thread(
              () -> {
                byte[] buffer = new byte[8192];
                try {
                  while (input.read(buffer) != -1) {
                    // Drain stream to avoid subprocess blocking.
                  }
                } catch (IOException ignored) {
                  // Stream may close on process termination.
                } finally {
                  try {
                    input.close();
                  } catch (IOException ignored) {
                    // Ignore cleanup exceptions.
                  }
                }
              },
              "local-instance-stream-drainer");
      thread.setDaemon(true);
      return thread;
    }

    private static void join(Thread thread) {
      if (thread != null) {
        try {
          thread.join(2000);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      }
    }
  }
}
