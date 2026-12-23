package org.integratedmodelling.klab.resources;

import java.io.File;
import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.ListBranchCommand;
import org.eclipse.jgit.internal.storage.file.FileRepository;
import org.eclipse.jgit.lib.Ref;
import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.klab.api.authentication.CRUDOperation;
import org.integratedmodelling.klab.api.collections.Triple;
import org.integratedmodelling.klab.api.data.RepositoryState;
import org.integratedmodelling.klab.api.exceptions.KlabIOException;
import org.integratedmodelling.klab.api.exceptions.KlabInternalErrorException;
import org.integratedmodelling.klab.api.knowledge.organization.ProjectStorage;
import org.integratedmodelling.klab.api.lang.kim.KlabDocument;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.api.view.UIView;
import org.integratedmodelling.klab.utilities.Utils;

public class FileProjectStorage implements ProjectStorage {

  private File file;

  public RepositoryState getRepositoryState() {

    RepositoryState ret = new RepositoryState();

    String currentBranch;
    RepositoryState.Status overallStatus = RepositoryState.Status.UNTRACKED;

    if (isTracked()) {

      try (var repository = new FileRepository(rootFolder + File.separator + ".git")) {

        try (var git = Git.wrap(repository)) {

          overallStatus = RepositoryState.Status.CLEAN;
          ret.setCurrentBranch(repository.getBranch());

          var status = git.status().call();

          var branches = git.branchList().setListMode(ListBranchCommand.ListMode.ALL).call();

          Set<String> branchNames = new HashSet<>();
          for (var branchName : branches.stream().map(Ref::getName).toList()) {
            if (branchName.startsWith("refs/heads/")) {
              branchNames.add(branchName.substring("refs/heads/".length()));
            } else if (branchName.startsWith("refs/remotes/origin/")
                && !branchName.endsWith("/HEAD")) {
              branchNames.add(branchName.substring("refs/remotes/origin/".length()));
            }
          }

          ret.getBranchNames().addAll(branchNames.stream().sorted().toList());

          for (var remote : git.remoteList().call()) {
            if ("origin".equals(remote.getName()) && !remote.getURIs().isEmpty()) {
              ret.setRepositoryUrl(new URI(remote.getURIs().getFirst().toASCIIString()).toURL());
            }
          }

          for (var changed : status.getModified()) {
            ret.getModifiedPaths().add(changed);
            overallStatus = RepositoryState.Status.MODIFIED;
          }
          for (var changed : status.getUntracked()) {
            ret.getUntrackedPaths().add(changed);
            if (overallStatus == RepositoryState.Status.CLEAN) {
              overallStatus = RepositoryState.Status.MODIFIED;
            }
          }
          for (var changed : status.getUntrackedFolders()) {
            ret.getUntrackedFolders().add(changed);
            if (overallStatus == RepositoryState.Status.CLEAN) {
              overallStatus = RepositoryState.Status.MODIFIED;
            }
          }
          for (var changed : status.getAdded()) {
            ret.getAddedPaths().add(changed);
            if (overallStatus == RepositoryState.Status.CLEAN) {
              overallStatus = RepositoryState.Status.MODIFIED;
            }
          }
          for (var changed : status.getConflicting()) {
            ret.getConflictingPaths().add(changed);
            overallStatus = RepositoryState.Status.CONFLICTED;
          }
          for (var changed : status.getUncommittedChanges()) {
            ret.getUncommittedPaths().add(changed);
            if (overallStatus == RepositoryState.Status.CLEAN) {
              overallStatus = RepositoryState.Status.MODIFIED;
            }
          }
          for (var changed : status.getRemoved()) {
            ret.getRemovedPaths().add(changed);
            if (overallStatus == RepositoryState.Status.CLEAN) {
              overallStatus = RepositoryState.Status.MODIFIED;
            }
          }
        }
      } catch (Exception e) {
        ret.getNotifications().add(Notification.error(e, UIView.Interactivity.DISPLAY));
      }

      ret.setOverallStatus(overallStatus);

    } else {
      ret.getNotifications()
          .add(Notification.info("Project " + projectName + " is not shared on a " + "repository"));
    }
    return ret;
  }

  //    public void updateMetadata(Project project, KlabDocument<?> resource, Scope scope) {
  //
  //        if (isTracked() && project instanceof ProjectImpl pimpl && project.getRepository()
  // instanceof
  //        RepositoryImpl projectMetadata) {
  //
  //            try (var repository = new FileRepository(rootFolder + File.separator + ".git")) {
  //
  //                try (var git = Git.wrap(repository)) {
  //
  //                    projectMetadata.setStatus(Repository.Status.TRACKED);
  //                    projectMetadata.setCurrentBranch(repository.getBranch());
  //
  //                    var status = git.status().call();
  //
  //                    if (projectMetadata.getBranches().isEmpty()) {
  //                        // TODO not doing this unless all branches are empty. When we add/remove
  //                         branches
  //                        //  we must change them manually
  //                        var branches =
  //
  // git.branchList().setListMode(ListBranchCommand.ListMode.ALL).call();
  //
  //                        Set<String> branchNames = new HashSet<>();
  //                        for (var branchName : branches.stream().map(Ref::getName).toList()) {
  //                            branchName = Utils.Paths.getLast(branchName, '/');
  //                            branchNames.add(branchName);
  //                        }
  //
  //                        projectMetadata.getBranches().addAll(branchNames);
  //
  //                        for (var remote : git.remoteList().call()) {
  //                            if ("origin".equals(remote.getName()) &&
  // !remote.getURIs().isEmpty()) {
  //                                projectMetadata.setRepositoryUrl(new
  // URI(remote.getURIs().getFirst()
  //                                .toASCIIString()).toURL());
  //                            }
  //                        }
  //                    }
  //
  //                    if (resource != null) {
  //                        if (resource instanceof KlabDocumentImpl<?> document) {
  //                            var resourceType = ProjectStorage.ResourceType.classify(resource);
  //                            if (resourceType != null) {
  //
  //                                var filePath =
  // ProjectStorage.getRelativeFilePath(resource.getUrn(),
  //                                        resourceType, "/");
  //
  //                                if (status.getModified().contains(filePath)) {
  //                                    document.setRepositoryStatus(Repository.Status.MODIFIED);
  //                                } else if (status.getUntracked().contains(filePath)) {
  //                                    document.setRepositoryStatus(Repository.Status.UNTRACKED);
  //                                } else {
  //                                    document.setRepositoryStatus(Repository.Status.CLEAN);
  //                                }
  //                            }
  //                        }
  //
  //                    } else {
  //
  //
  //                        for (var changed : status.getModified()) {
  //                            var document = pimpl.findDocument(changed);
  //                            if (document instanceof KlabDocumentImpl<?> doc) {
  //                                doc.setRepositoryStatus(Repository.Status.MODIFIED);
  //                            }
  //                        }
  //                        for (var changed : status.getUntracked()) {
  //                            var document = pimpl.findDocument(changed);
  //                            if (document instanceof KlabDocumentImpl<?> doc) {
  //                                doc.setRepositoryStatus(Repository.Status.UNTRACKED);
  //                            }
  //                        }
  //                        for (var changed : status.getUntrackedFolders()) {
  //                            var document = pimpl.findDocument(changed);
  //                            if (document instanceof KlabDocumentImpl<?> doc) {
  //                                doc.setRepositoryStatus(Repository.Status.UNTRACKED);
  //                            }
  //                        }
  //                        for (var changed : status.getAdded()) {
  //                            var document = pimpl.findDocument(changed);
  //                            if (document instanceof KlabDocumentImpl<?> doc) {
  //                                doc.setRepositoryStatus(Repository.Status.UNTRACKED);
  //                            }
  //                        }
  //                        for (var changed : status.getConflicting()) {
  //                            var document = pimpl.findDocument(changed);
  //                            if (document instanceof KlabDocumentImpl<?> doc) {
  //                                doc.setRepositoryStatus(Repository.Status.UNTRACKED);
  //                            }
  //                        }
  //                        for (var changed : status.getUncommittedChanges()) {
  //                            var document = pimpl.findDocument(changed);
  //                            if (document instanceof KlabDocumentImpl<?> doc) {
  //                                doc.setRepositoryStatus(Repository.Status.UNTRACKED);
  //                            }
  //                        }
  //                        for (var changed : status.getRemoved()) {
  //                            var document = pimpl.findDocument(changed);
  //                            if (document instanceof KlabDocumentImpl<?> doc) {
  //                                doc.setRepositoryStatus(Repository.Status.UNTRACKED);
  //                            }
  //                        }
  //
  //                    }
  //                }
  //            } catch (Exception e) {
  //                scope.error(e);
  //            }
  //        }
  //    }

  public String getDocumentUrn(ResourceType type, URL url) {

    try {
      File file = Path.of(url.toURI()).toFile();
      /*
      relative path
       */
      var relativePath = rootFolder.toPath().relativize(file.toPath());
      var data = ProjectStorage.getDocumentData(relativePath.toString(), File.separator);
      return data != null && data.getFirst() == type ? data.getSecond() : null;
    } catch (Exception e) {
      throw new KlabIOException(e);
    }
  }

  /**
   * Return the file URL from the document path using the passed separator
   *
   * @param path
   * @param separator
   * @return a valid file URL or null
   */
  public URL getDocumentUrl(String path, String separator) {
    File file =
        new File(
            rootFolder
                + File.separator
                + (path.startsWith(separator) ? path.substring(separator.length()) : path)
                    .replace(separator, File.separator));
    try {
      return file.toURI().toURL();
    } catch (MalformedURLException e) {
    }
    return null;
  }

  @FunctionalInterface
  public interface ChangeNotifier {
    void apply(String projectName, List<Triple<ResourceType, CRUDOperation, URL>> changes);
  }

  private FileWatcher watcher;

  private final File rootFolder;
  private final String projectName;
  private final AtomicBoolean locked = new AtomicBoolean(false);

  public FileProjectStorage(File rootFolder, String projectName, ChangeNotifier notifier) {
    this.rootFolder = rootFolder;
    this.projectName = projectName;
    // install file monitor
    if (notifier != null) {
      this.watcher =
          new FileWatcher(
              this.rootFolder,
              (changedFile, action) -> {
                var relativePath =
                    this.rootFolder.toPath().relativize(changedFile.toPath()).toString();
                var documentData = ProjectStorage.getDocumentData(relativePath, File.separator);
                ResourceType type = documentData == null ? null : documentData.getFirst();
                CRUDOperation operation = null;
                if (action == StandardWatchEventKinds.ENTRY_MODIFY) {
                  operation = CRUDOperation.UPDATE;
                } else if (action == StandardWatchEventKinds.ENTRY_CREATE) {
                  operation = CRUDOperation.CREATE;
                } else if (action == StandardWatchEventKinds.ENTRY_DELETE) {
                  operation = CRUDOperation.DELETE;
                }

                if (operation != null && type != null && !locked.get()) {
                  try {
                    notifier.apply(
                        projectName,
                        List.of(Triple.of(type, operation, changedFile.toURI().toURL())));
                  } catch (MalformedURLException e) {
                    throw new KlabIOException(e);
                  }
                }
              });
      this.watcher.start();
    }
  }

  @Override
  public Type getType() {
    return Type.FILE;
  }

  @Override
  public String getProjectName() {
    return projectName;
  }

  @Override
  public URL getUrl() {
    try {
      return rootFolder.toURI().toURL();
    } catch (MalformedURLException e) {
      throw new KlabIOException(e);
    }
  }

  //    public Repository.Modifications pullChanges(Scope scope) {
  //        if (isTracked()) {
  //            return Utils.Git.fetchAndMerge(rootFolder, scope);
  //        }
  //        return new Repository.Modifications();
  //    }

  public void lock(boolean locked) {
    this.locked.set(locked);
  }

  public boolean isLocked() {
    return this.locked.get();
  }

  public boolean isTracked() {
    var gitDir = new File(rootFolder + File.separator + ".git");
    return gitDir.isDirectory();
  }

  public File getRootFolder() {
    return rootFolder;
  }

  @Override
  public List<URL> listResources(ResourceType... types) {
    List<URL> ret = new ArrayList<>();
    for (var type : types) {
      switch (type) {
        case ONTOLOGY -> {
          collectResources(".kwv", "src", true, ret);
        }
        case MODEL_NAMESPACE -> {
          collectResources(".kim", "src", true, ret);
        }
        case MANIFEST -> {
          collectResources("manifest.json", "META-INF", false, ret);
        }
        case PROJECT_SETTINGS -> {
          var settings = rootFolder.toPath().resolve("META-INF/project.json");
          if (Files.isRegularFile(settings)) {
            try {
              ret.add(settings.toUri().toURL());
            } catch (MalformedURLException e) {
              throw new KlabIOException(e);
            }
          }
        }
        case DOCUMENTATION_NAMESPACE -> {
          collectResources(".json", "docs", false, ret);
        }
        case STRATEGY -> {
          collectResources(".obs", "strategies", false, ret);
        }
        case BEHAVIOR -> {
          collectResources(".kactor", "behaviors", true, ret);
          collectResources(".kactors", "behaviors", true, ret);
        }
        case APPLICATION -> {
          collectResources(".kactor", "apps", true, ret);
          collectResources(".kactors", "apps", true, ret);
        }
        case SCRIPT -> {
          collectResources(".kactor", "scripts", true, ret);
          collectResources(".kactors", "scripts", true, ret);
        }
        case TESTCASE -> {
          collectResources(".kactor", "testcases", true, ret);
          collectResources(".kactors", "testcases", true, ret);
        }
        case BEHAVIOR_COMPONENT -> {
          // FIXME obsolete; behaviors, tasks and components are together
          collectResources(".kactor", "components", true, ret);
        }
        case RESOURCE -> {
          // FIXME obsolete
          collectResources("resource.json", "resources", false, ret);
        }
        case RESOURCE_ASSET -> {
          // FIXME obsolete
          // ehm - requires the resource name, then pass * as extension
        }
      }
    }
    return ret;
  }

  /**
   * Redefine to implement different storage strategies.
   *
   * @param extension extension w/o dot, or * for all files
   * @param sourceFolder will be recursed into unless recurse is false
   * @param recurse
   * @param resultUrls
   */
  protected void collectResources(
      String extension, String sourceFolder, boolean recurse, List<URL> resultUrls) {

    File root =
        new File(this.rootFolder + File.separator + sourceFolder.replaceAll("/", File.separator));
    if (root.isDirectory()) {
      scanDirectory(root, extension, recurse, resultUrls);
    }
  }

  private void scanDirectory(File root, String extension, boolean recurse, List<URL> resultUrls) {
    var files = root.listFiles();
    if (files != null) {
      for (var file : files) {
        if (file.isDirectory() && recurse) {
          scanDirectory(file, extension, true, resultUrls);
        } else if (extension.equals("*") || file.toString().endsWith(extension)) {
          try {
            resultUrls.add(file.toURI().toURL());
          } catch (MalformedURLException e) {
            throw new KlabIOException(e);
          }
        }
      }
    }
  }

  @Override
  public URL create(KlabDocument<?> document, Scope scope) {
    var resourceType = ProjectStorage.ResourceType.classify(document);
    var resourceId = document.getUrn();
    return create(resourceId, resourceType, document.getSourceCode(), scope);
  }

  // TODO pass the source code from the template or from an existing document
  @Override
  public URL create(String resourceId, ResourceType resourceType, String contents, Scope scope) {
    if (resourceType == ResourceType.ADDITIONAL_MATERIAL) {
      try {
        ProjectMaterialIO.write(
            this,
            resourceId,
            contents.getBytes(java.nio.charset.StandardCharsets.UTF_8),
            org.integratedmodelling.klab.api.services.ResourcesService.SubmissionMode.ADD);
        return locate(resourceId, resourceType);
      } catch (IOException e) {
        throw new KlabIOException(e);
      }
    }

    if (!rootFolder.exists()) {
      rootFolder.mkdirs();
    }

    var relativePath = ProjectStorage.getRelativeFilePath(resourceId, resourceType);
    File file = new File(rootFolder + File.separator + relativePath);

    if (file.exists()) {
      throw new KlabIOException("Cannot overwrite existing document " + file);
    }

    try {

      URL ret = file.toURI().toURL();
      Utils.Files.writeStringToFile(contents, file);

      if (isTracked()) {
        try (var repository = new FileRepository(rootFolder + File.separator + ".git")) {
          try (var git = Git.wrap(repository)) {
            var command = git.add().addFilepattern(relativePath);
            command.call();
            // TODO call setAuthor()/setCommitter(), requires scope
            var commit = git.commit().setMessage(resourceType.name() + " added: " + relativePath);
            if (scope instanceof UserScope userScope) {
              commit.setAuthor(
                  userScope.getUser().getUsername(), userScope.getUser().getEmailAddress());
            }
            commit.call();
          }
        } catch (Throwable t) {
          Logging.INSTANCE.error(
              "File add failed: " + resourceType.name().toLowerCase() + " " + relativePath, t);
        }
      }

      return ret;

    } catch (Throwable t) {
      Logging.INSTANCE.error(t);
      throw new KlabInternalErrorException(t);
    }
  }

  @Override
  public boolean isReadOnly() {
    return false;
  }

  @Override
  public boolean isFilesystemBased() {
    return true;
  }

  public URL update(ResourceType resourceType, String urn, String content) {
    return update(resourceType, urn, urn, content);
  }

  /** Update a document, moving it to its canonical path when its declared URN changes. */
  public URL update(
      ResourceType resourceType, String previousUrn, String updatedUrn, String content) {
    return update(resourceType, previousUrn, updatedUrn, content, false);
  }

  public URL update(
      ResourceType resourceType,
      String previousUrn,
      String updatedUrn,
      String content,
      boolean overwriteExisting) {
    if (resourceType == ResourceType.ADDITIONAL_MATERIAL) {
      if (!previousUrn.equals(updatedUrn))
        throw new KlabIOException("Material rename requires explicit create and delete");
      try {
        ProjectMaterialIO.write(
            this,
            updatedUrn,
            content.getBytes(java.nio.charset.StandardCharsets.UTF_8),
            overwriteExisting
                ? org.integratedmodelling.klab.api.services.ResourcesService.SubmissionMode
                    .CREATE_OR_UPDATE
                : org.integratedmodelling.klab.api.services.ResourcesService.SubmissionMode.UPDATE);
        return locate(updatedUrn, resourceType);
      } catch (IOException e) {
        throw new KlabIOException(e);
      }
    }
    try {
      File previousFile =
          new File(
              rootFolder
                  + File.separator
                  + ProjectStorage.getRelativeFilePath(previousUrn, resourceType, File.separator));
      File updatedFile =
          new File(
              rootFolder
                  + File.separator
                  + ProjectStorage.getRelativeFilePath(updatedUrn, resourceType, File.separator));

      if (!previousFile.equals(updatedFile)) {
        if (!previousFile.isFile()) {
          throw new KlabIOException("Cannot rename missing document " + previousFile);
        }
        if (updatedFile.exists() && !overwriteExisting) {
          throw new KlabIOException("Cannot rename document over existing file " + updatedFile);
        }
        Files.createDirectories(updatedFile.toPath().getParent());
        try {
          if (overwriteExisting) {
            Files.move(
                previousFile.toPath(),
                updatedFile.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
          } else {
            Files.move(previousFile.toPath(), updatedFile.toPath(), StandardCopyOption.ATOMIC_MOVE);
          }
        } catch (AtomicMoveNotSupportedException e) {
          if (overwriteExisting) {
            Files.move(
                previousFile.toPath(), updatedFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
          } else {
            Files.move(previousFile.toPath(), updatedFile.toPath());
          }
        }
      }

      Utils.Files.writeStringToFile(content, updatedFile);
      return updatedFile.toURI().toURL();
    } catch (Exception e) {
      throw new KlabIOException(e);
    }
  }

  /** Mutate a retained authoring source by its physical identity, never by a declared URN. */
  private Path existingOntologySource(URL source) throws Exception {
    if (source == null || !"file".equalsIgnoreCase(source.getProtocol()))
      throw new IOException("Ontology source must be a project-owned file");
    var requested = Path.of(source.toURI());
    if (Files.isSymbolicLink(requested)) throw new IOException("Symbolic ontology source is not editable");
    var root = rootFolder.toPath().toRealPath();
    var target = requested.toRealPath();
    if (!target.startsWith(root.resolve("src")) || !Files.isRegularFile(target)
        || !target.getFileName().toString().endsWith(".kwv"))
      throw new IOException("Ontology source is outside the project's source tree");
    return target;
  }

  public String readExistingOntologySource(URL source) {
    try { return Files.readString(existingOntologySource(source), java.nio.charset.StandardCharsets.UTF_8); }
    catch (Exception failure) { throw new KlabIOException(failure); }
  }

  /** Keep the physical path even when an unsupported authoring declaration is renamed. */
  public void writeExistingOntologySource(URL source, String content) {
    try {
      Files.writeString(existingOntologySource(source), content, java.nio.charset.StandardCharsets.UTF_8,
          StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS);
    } catch (Exception failure) { throw new KlabIOException(failure); }
  }

  public void deleteExistingOntologySource(URL source) {
    try {
      var target = existingOntologySource(source);
      if (isTracked()) try (var git = Git.open(rootFolder)) {
        var relative = rootFolder.toPath().toRealPath().relativize(target).toString().replace('\\', '/');
        if (git.getRepository().readDirCache().getEntry(relative) != null) {
          git.rm().addFilepattern(relative).call(); return;
        }
      }
      Files.delete(target);
    } catch (Exception failure) { throw new KlabIOException(failure); }
  }

  /** Stage only the selected untracked document files in one Git index update. */
  public int stageDocuments(String[] paths) {
    return updateDocumentIndex(paths, true);
  }

  /** Unstage only new additions and preserve their working files. */
  public int unstageDocuments(String[] paths) {
    return updateDocumentIndex(paths, false);
  }

  private int updateDocumentIndex(String[] paths, boolean stage) {
    if (!isTracked()) {
      throw new KlabIOException("Project " + getProjectName() + " has no Git repository");
    }
    if (paths == null || paths.length == 0) {
      throw new KlabIOException("Select at least one document");
    }

    try (var git = Git.open(rootFolder)) {
      var root = rootFolder.toPath().toRealPath();
      var selected = new LinkedHashSet<String>();
      for (var path : paths) {
        var document = ProjectStorage.getDocumentData(path);
        if (document == null
            || document.getFirst() == ResourceType.MANIFEST
            || document.getFirst() == ResourceType.PROJECT_SETTINGS
            || path.indexOf('\\') >= 0) {
          throw new IOException("Invalid project document path: " + path);
        }
        var target = root.resolve(path).normalize();
        if (!target.startsWith(root)
            || !root.relativize(target).toString().replace('\\', '/').equals(path)
            || !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)
            || !target.toRealPath().equals(target)) {
          throw new IOException("Document is not a regular project file: " + path);
        }
        selected.add(path);
      }

      var status = git.status().call();
      selected.retainAll(stage ? status.getUntracked() : status.getAdded());
      if (!selected.isEmpty()) {
        if (stage) {
          var add = git.add();
          selected.forEach(add::addFilepattern);
          add.call();
        } else {
          var remove = git.rm().setCached(true);
          selected.forEach(remove::addFilepattern);
          remove.call();
        }
      }
      return selected.size();
    } catch (Exception e) {
      throw new KlabIOException(e);
    }
  }

  /** Remove a document from the working tree and stage its removal when tracked. */
  public void deleteDocument(String urn, ResourceType resourceType) {
    if (resourceType == ResourceType.ADDITIONAL_MATERIAL) {
      try {
        ProjectMaterialIO.delete(this, urn);
        return;
      } catch (IOException e) {
        throw new KlabIOException(e);
      }
    }
    var document = locate(urn, resourceType);
    if (document == null) {
      throw new KlabIOException("Document " + urn + " was not found");
    }
    try {
      var root = rootFolder.toPath().toRealPath();
      var target = Path.of(document.toURI()).toRealPath();
      if (!target.startsWith(root) || target.equals(root)) {
        throw new IOException("Document is outside the project");
      }
      if (isTracked()) {
        try (var git = Git.open(rootFolder)) {
          String path = root.relativize(target).toString().replace('\\', '/');
          var index = git.getRepository().readDirCache();
          if (index.getEntry(path) != null) {
            git.rm().addFilepattern(path).call();
            return;
          }
        }
      }
      java.nio.file.Files.delete(target);
    } catch (Exception e) {
      throw new KlabIOException(e);
    }
  }

  /** Return the URL of an existing document, or null if it is absent. */
  public URL locate(String urn, ResourceType resourceType) {
    try {
      if (resourceType == ResourceType.ADDITIONAL_MATERIAL
          && ProjectMaterialIO.read(this, urn) == null) return null;
      File resourceFile =
          new File(
              rootFolder
                  + File.separator
                  + ProjectStorage.getRelativeFilePath(urn, resourceType, File.separator));
      return resourceFile.isFile() ? resourceFile.toURI().toURL() : null;
    } catch (Exception e) {
      throw new KlabIOException(e);
    }
  }

  public class FileWatcher extends Thread {
    private final File rootDirectory;
    private final BiConsumer<File, WatchEvent.Kind<?>> action;
    private final AtomicBoolean stop = new AtomicBoolean(false);
    private final Map<WatchKey, Path> keyPathMap = new HashMap<>();

    public FileWatcher(File rootDirectory, BiConsumer<File, WatchEvent.Kind<?>> actionOnChange) {
      this.rootDirectory = rootDirectory;
      this.action = actionOnChange;
    }

    public boolean isStopped() {
      return stop.get();
    }

    public void stopThread() {
      stop.set(true);
    }

    @Override
    public void run() {
      try (WatchService watcher = FileSystems.getDefault().newWatchService()) {
        Path path = rootDirectory.toPath();
        registerDirectory(watcher, path);
        while (!isStopped()) {

          WatchKey key = watcher.take();
          // Let a checkout or atomic save settle before draining this directory's events.
          // A single MODIFY is meaningful too. Do not depend on a second timestamp event.
          Thread.sleep(250);
          Map<File, WatchEvent.Kind<?>> events = new LinkedHashMap<>();
          for (WatchEvent<?> event : key.pollEvents()) {

            WatchEvent.Kind<?> kind = event.kind();

            @SuppressWarnings("unchecked")
            WatchEvent<Path> ev = (WatchEvent<Path>) event;
            Path filename = ev.context();

            if (kind == StandardWatchEventKinds.OVERFLOW) {
              Thread.yield();
              continue;
            } else {
              var file = keyPathMap.get(key).resolve(filename).toFile();
              // Keep the first structural event. DELETE then CREATE is a replacement,
              // CREATE then MODIFY is a new document. Final existence is checked below.
              events.merge(file, kind, (first, next) ->
                  first == StandardWatchEventKinds.ENTRY_MODIFY ? next : first);
            }
          }
          if (!key.reset()) keyPathMap.remove(key);
          for (var event : events.entrySet()) {
            var file = event.getKey();
            var kind = event.getValue();
            // A replace can span more than one watch batch. Never announce a delete
            // for a replacement already present, or a create for a vanished file.
            if (Files.notExists(file.toPath())) {
              kind = StandardWatchEventKinds.ENTRY_DELETE;
            } else if (kind == StandardWatchEventKinds.ENTRY_DELETE) {
              if (!Files.isRegularFile(file.toPath())) continue;
              kind = StandardWatchEventKinds.ENTRY_MODIFY;
            }
            action.accept(file, kind);
          }
        }
      } catch (Throwable e) {
        // Log or rethrow the error
        throw new KlabIOException(e);
      }
    }

    private void registerDirectory(WatchService watcher, Path path) throws IOException {

      if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
          || ".git".equals(String.valueOf(path.getFileName()))) {
        return;
      }
      WatchKey key =
          path.register(
              watcher,
              StandardWatchEventKinds.ENTRY_CREATE,
              StandardWatchEventKinds.ENTRY_MODIFY,
              StandardWatchEventKinds.ENTRY_DELETE);
      keyPathMap.put(key, path);

      for (File f : path.toFile().listFiles()) {
        registerDirectory(watcher, f.toPath());
      }
    }
  }
}
