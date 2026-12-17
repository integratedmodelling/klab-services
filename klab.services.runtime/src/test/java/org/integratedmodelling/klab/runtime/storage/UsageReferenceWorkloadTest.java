package org.integratedmodelling.klab.runtime.storage;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import static org.integratedmodelling.klab.api.services.runtime.objects.UsageProtocol.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Stage 0 baseline. Count published transitions independently of any future usage collector. */
class UsageReferenceWorkloadTest {
  @TempDir Path directory;

  @Test
  void monthlyWorkSurvivesRetryAndReplay() throws Exception {
    TemporalProcessIntegrationTest.configure();
    int trials = Boolean.getBoolean("klab.profile.usage") ? 4 : 1;
    for (int trial = 1; trial <= trials; trial++) {
      var owner = new TemporalProcessIntegrationTest();
      owner.directory = Files.createDirectory(directory.resolve("trial-" + trial));
      try (var f = owner.new Fixture("elevation - 10")) {
        boolean enabled = !Boolean.getBoolean("klab.profile.usage.disabled");
        if (enabled) f.measureUsage();
        long start = System.nanoTime();
        f.failCommit = true;
        assertFalse(f.scheduler.advanceTo(TemporalProcessIntegrationTest.date("2014-02-01")));
        assertTrue(f.envelopes.isEmpty());
        assertTrue(f.measurements.isEmpty());
        assertTrue(f.journals.isEmpty());
        assertEquals(1, f.data.get(101L).size());
        f.failCommit = false;
        assertTrue(f.scheduler.advanceTo(TemporalProcessIntegrationTest.END), f::failureDescription);
        assertEquals(12, f.envelopes.size());
        f.restart();
        assertTrue(f.scheduler.advanceTo(TemporalProcessIntegrationTest.END), f::failureDescription);
        long elapsed = System.nanoTime() - start;

        assertEquals(12, f.envelopes.size());
        assertEquals(12, f.journals.size());
        assertEquals(enabled ? 12 : 0,f.measurements.size());
        assertEquals(13, f.data.get(101L).size()); // The initial state predates this workload.
        var commits = new HashSet<Long>();
        var events = new HashSet<String>();
        long cellSteps = 0;
        for (int month = 0; month < 12; month++) {
          var envelope = f.envelopes.get(month);
          var journal = f.journals.get(month);
          assertEquals(List.of(journal), envelope.journals());
          assertTrue(commits.add(envelope.commit().getId()));
          assertTrue(events.add(journal.eventId()));
          assertEquals(boundary(month), journal.start());
          assertEquals(boundary(month + 1), journal.end());
          if (enabled) {
            var receipt = f.measurements.get(month);
            assertEquals(1,receipt.work().size(),receipt::toString);
            var work = receipt.work().getFirst();
            assertEquals("cellStep",work.meter().name());
            assertEquals("3",work.quantity());
            assertEquals(List.of("101"),work.outputs());
            assertEquals(journal.start(),work.start());
            assertEquals(journal.end(),work.end());
            assertEquals(f.quality.getGeometry().encode(),receipt.geometries().get(work.support()));
          }
          assertEquals(List.of(101L), journal.changedAssets());
          assertEquals(1, envelope.qualities().size());
          assertEquals(101L, envelope.qualities().getFirst().observationId());
          // This expression visits each cell exactly once. Output size is not a general meter.
          var values = f.values(journal.end());
          int decrease = (month + 1) * 10;
          assertArrayEquals(new double[] {100 - decrease, 200 - decrease, 350 - decrease}, values);
          cellSteps += values.length;
        }
        assertEquals(36, cellSteps);
        if (enabled) {
          var batchEvents = new java.util.ArrayList<Event>();
          for (int i=0;i<12;i++) {
            var measurement = f.measurements.get(i);
            var event = new Event(Kind.COMMIT,Long.toString(f.envelopes.get(i).commit().getId()),
                boundary(i+1),new Twin("https://rt.example/dt/visitor","water","v1","tmp",
                "https://rt.example/dt/base"),measurement.authority().account(),"SIMULATION",null,measurement);
            assertTrue(event.valid(),event::toString);
            batchEvents.add(event);
          }
          if (trials > 1) {
            var bytes = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsBytes(
                new Batch(VERSION,new Producer("hub","rt","db"),batchEvents));
            var buffer = new java.io.ByteArrayOutputStream();
            try (var gzip = new java.util.zip.GZIPOutputStream(buffer)) { gzip.write(bytes); }
            System.out.printf("USAGE_MEASUREMENTS json=%d gzip=%d%n",bytes.length,buffer.size());
            Files.createDirectories(Path.of("target","usage-bench"));
            Files.write(Path.of("target","usage-bench","monthly.json"),bytes);
          }
        }
        if (trials > 1)
          System.out.printf("USAGE_REFERENCE trial=%d roots=%d cellSteps=%d elapsedNs=%d%n",
              trial, commits.size(), cellSteps, elapsed);
      }
    }
  }

  private static long boundary(int month) {
    return LocalDate.of(2014, 1, 1).plusMonths(month).atStartOfDay(ZoneOffset.UTC)
        .toInstant().toEpochMilli();
  }
}
