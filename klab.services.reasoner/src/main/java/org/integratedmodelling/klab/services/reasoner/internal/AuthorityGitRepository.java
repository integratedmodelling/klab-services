package org.integratedmodelling.klab.services.reasoner.internal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ConcurrentModificationException;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.dircache.DirCache;
import org.eclipse.jgit.dircache.DirCacheEditor;
import org.eclipse.jgit.lib.*;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.transport.*;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.integratedmodelling.klab.utilities.Utils;

/** Reads blobs from main and pushes one ordinary fast-forward commit. No shared working tree. */
final class AuthorityGitRepository {
  private static final String MAIN = "refs/heads/main", TRACKING = "refs/remotes/origin/main";
  private static final long REFRESH = Duration.ofSeconds(30).toNanos();
  private static final int MAX_BYTES = 16 * 1024 * 1024;
  private final Path directory;
  private final String url;
  private long checked;
  private ObjectId head;

  record Version(ObjectId head, String blob, String json, RepositoryCodelists document) {}

  AuthorityGitRepository(Path directory, String url) { this.directory = directory; this.url = url; }

  private Repository open() throws IOException {
    var repository = new FileRepositoryBuilder().setGitDir(directory.toFile()).setBare().build();
    if (!repository.getObjectDatabase().exists()) {
      try { Files.createDirectories(directory); repository.create(true); }
      catch (IOException failure) { repository.close(); throw failure; }
    }
    return repository;
  }

  synchronized ObjectId head(boolean fresh) {
    if (!fresh && head != null && System.nanoTime() - checked < REFRESH) return head;
    try (var repository = open(); var git = new Git(repository)) {
      try {
        git.fetch().setRemote(url).setRefSpecs(new RefSpec("+" + MAIN + ":" + TRACKING))
            .setTagOpt(TagOpt.NO_TAGS).setTimeout(15).setCredentialsProvider(null).call();
      } catch (Exception offline) {
        if (fresh || repository.exactRef(TRACKING) == null)
          throw new IllegalStateException("Cannot fetch the authority repository main branch", offline);
      }
      head = repository.resolve(TRACKING);
      if (head == null) throw new IllegalStateException("The authority repository has no main branch");
      checked = System.nanoTime();
      return head;
    } catch (IOException e) { throw new IllegalStateException("Cannot open the authority repository cache", e); }
  }

  record Blob(String id, byte[] bytes) {}

  synchronized Blob readBlob(ObjectId revision, String path, int maxBytes) {
    try (var repository = open(); var walk = new RevWalk(repository);
         var tree = TreeWalk.forPath(repository, path, walk.parseCommit(revision).getTree())) {
      if (tree == null) return new Blob(ObjectId.zeroId().name(), null);
      if (!FileMode.REGULAR_FILE.equals(tree.getFileMode(0)))
        throw new IllegalArgumentException("The authority repository document must be a regular file: " + path);
      var id = tree.getObjectId(0);
      var bytes = repository.open(id, Constants.OBJ_BLOB).getBytes(maxBytes);
      return new Blob(id.name(), bytes);
    } catch (IOException e) { throw new IllegalStateException("Cannot read authority repository document " + path, e); }
  }

  synchronized Version read(ObjectId revision, String path) {
    var blob = readBlob(revision, path, MAX_BYTES);
    if (blob.bytes() == null) return new Version(revision, blob.id(), null, RepositoryCodelists.EMPTY);
    var json = new String(blob.bytes(), StandardCharsets.UTF_8);
    return new Version(revision, blob.id(), json, RepositoryCodelists.parse(json));
  }

  synchronized Version commit(String path, Version base, RepositoryCodelists document, String message,
                              CredentialsProvider credentials) {
    try (var repository = open(); var walk = new RevWalk(repository);
         var reader = repository.newObjectReader(); var insert = repository.newObjectInserter(); var git = new Git(repository)) {
      var parent = walk.parseCommit(base.head());
      var index = DirCache.read(reader, parent.getTree());
      byte[] bytes = document.bytes();
      if (bytes.length > MAX_BYTES) throw new IllegalArgumentException("Authority codelists exceed the document size limit");
      var blob = insert.insert(Constants.OBJ_BLOB, bytes);
      var editor = index.editor();
      editor.add(new DirCacheEditor.PathEdit(path) {
        @Override public void apply(org.eclipse.jgit.dircache.DirCacheEntry entry) {
          entry.setFileMode(FileMode.REGULAR_FILE); entry.setObjectId(blob);
        }
      });
      editor.finish();
      var commit = new CommitBuilder();
      var author = new PersonIdent("k.LAB Reasoner", "reasoner@integratedmodelling.org");
      commit.setAuthor(author); commit.setCommitter(author); commit.setMessage(message);
      commit.setTreeId(index.writeTree(insert)); commit.setParentId(parent);
      var next = insert.insert(commit);
      insert.flush();
      var push = git.push().setRemote(url).setRefSpecs(new RefSpec(next.name() + ":" + MAIN))
          .setRefLeaseSpecs(new RefLeaseSpec(MAIN, parent.name())).setTimeout(20)
          .setCredentialsProvider(credentials)
          .setTransportConfigCallback(t -> Utils.Git.secureTransport(t, credentials));
      var update = push.call().iterator().next().getRemoteUpdate(MAIN);
      if (update.getStatus() != RemoteRefUpdate.Status.OK && update.getStatus() != RemoteRefUpdate.Status.UP_TO_DATE) {
        if (update.getStatus() == RemoteRefUpdate.Status.REJECTED_NONFASTFORWARD
            || update.getStatus() == RemoteRefUpdate.Status.REJECTED_REMOTE_CHANGED)
          throw new ConcurrentModificationException("Repository main changed. Refresh before saving.");
        throw new IllegalStateException("Repository rejected the codelist commit (" + update.getStatus() + ")");
      }
      // The remote accepted the edit. A later fetch repairs the disposable cache after a crash.
      head = next;
      checked = 0;
      return new Version(next, blob.name(), new String(bytes, StandardCharsets.UTF_8), document);
    } catch (ConcurrentModificationException | IllegalArgumentException e) { checked = 0; throw e; }
    catch (Exception e) { checked = 0; throw new IllegalStateException("Cannot publish authority codelists to main. Refresh to check the published revision.", e); }
  }
}
