package org.integratedmodelling.common.distribution;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.apache.commons.exec.CommandLine;
import org.integratedmodelling.klab.api.configuration.Setting;
import org.integratedmodelling.klab.api.configuration.Settings;
import org.integratedmodelling.klab.api.engine.distribution.Distribution;
import org.integratedmodelling.klab.api.engine.distribution.LocalInstance;
import org.integratedmodelling.klab.api.engine.distribution.Stack;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DetachedLocalInstanceTest {
  @TempDir Path temp;

  @Test
  void redirectsOutputAndCanBeStoppedByAReattachedInstance() throws Exception {
    var product = mock(Distribution.Product.class);
    when(product.getType()).thenReturn(Distribution.Product.Type.RUNTIME_SERVICE);
    var work = Files.createDirectory(temp.resolve("product with spaces"));
    when(product.getLocalPath()).thenReturn(work.toFile());
    var settings = mock(Settings.class);
    when(settings.get(Setting.RUN_DIRECTORY, File.class)).thenReturn(temp.toFile());
    var source = Files.writeString(work.resolve("Service.java"), """
        class Service {
          public static void main(String[] args) throws Exception {
            System.out.println(args[0]);
            Thread.sleep(60_000);
          }
        }
        """);
    var java = ProcessHandle.current().info().command().orElseThrow();

    var launcher = new LocalInstanceImpl(product, settings, Stack.Tag.LATEST_STABLE) {
      @Override
      protected CommandLine getCommandLine(Distribution.Product product, Settings settings) {
        var command = new CommandLine(java);
        command.addArgument(source.toString());
        command.addArgument("argument with spaces");
        return command;
      }

      @Override
      public Path getConfigurationPath() {
        return work;
      }
    };
    var log = temp.resolve(product.getType().getId() + ".log");
    try {
      assertTrue(launcher.start(LocalInstance.Option.DETACHED));
      await(() -> Files.exists(log) && log.toFile().length() > 0);
      assertEquals("argument with spaces", Files.readString(log).strip());
      var reattached = new JavaLocalInstance(product, settings, Stack.Tag.LATEST_STABLE);
      assertTrue(reattached.isAlive());
      assertTrue(reattached.stop());
      await(() -> !launcher.isAlive());
    } finally {
      if (launcher.isAlive()) launcher.stop();
    }
  }

  private static void await(BooleanSupplier condition) throws InterruptedException {
    long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
    while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
      TimeUnit.MILLISECONDS.sleep(20);
    }
    assertTrue(condition.getAsBoolean());
  }
}
