package org.integratedmodelling.klab.runtime.libraries;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.klab.api.actors.RuntimeAgent;
import org.integratedmodelling.klab.api.authentication.CRUDOperation;
import org.integratedmodelling.klab.api.authentication.ResourcePrivileges;
import org.integratedmodelling.klab.api.collections.Constant;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.data.RuntimeAsset;
import org.integratedmodelling.klab.api.data.table.ObservationTableResult;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.digitaltwin.ObservedEvent;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalArgumentException;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalStateException;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Concept;
import org.integratedmodelling.klab.api.knowledge.KlabAsset;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.Urn;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.scale.Scale;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.TimeDuration;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.TimeInstant;
import org.integratedmodelling.klab.api.knowledge.organization.ProjectMaterial;
import org.integratedmodelling.klab.api.lang.Quantity;
import org.integratedmodelling.klab.api.lang.kactors.KActorsBehavior;
import org.integratedmodelling.klab.api.lang.kim.KimConcept;
import org.integratedmodelling.klab.api.lang.kim.KimNamespace;
import org.integratedmodelling.klab.api.lang.kim.KimObservable;
import org.integratedmodelling.klab.api.lang.kim.KimObservationStrategyDocument;
import org.integratedmodelling.klab.api.lang.kim.KimOntology;
import org.integratedmodelling.klab.api.lang.kim.KlabDocument;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.Persistence;
import org.integratedmodelling.klab.api.scope.SessionScope;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint;
import org.integratedmodelling.klab.api.services.resources.ResourceInfo;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.services.runtime.extension.Actor;
import org.integratedmodelling.klab.api.services.runtime.extension.AgentAdapter;
import org.integratedmodelling.klab.api.services.runtime.extension.Library;
import org.integratedmodelling.klab.api.services.runtime.extension.Verb;
import org.integratedmodelling.klab.api.utils.Utils;
import org.integratedmodelling.klab.runtime.kactors.AgentScope;
import org.integratedmodelling.klab.runtime.kactors.RuntimeAgentBase;
import org.integratedmodelling.klab.runtime.kactors.TestCaseBase;
import org.integratedmodelling.common.services.client.engine.TableObservation;
import org.integratedmodelling.klab.api.lang.kim.KimSymbolDefinition;
import org.integratedmodelling.klab.runtime.table.ObservationTableText;
import org.integratedmodelling.klab.services.base.BaseService;
import org.integratedmodelling.klab.services.base.EmailManager;
import org.integratedmodelling.klab.services.scopes.ServiceUserScope;

@Library(name = "core")
public class CoreActorLibrary {

  @Actor(name = "ui", description = "Toolkit-neutral application user interface")
  public static class Ui {
    private static org.integratedmodelling.klab.runtime.kactors.view.UiExecution cursor(
        RuntimeAgent.Scope scope) {
      if (scope instanceof AgentScope agent && agent.ui() != null) return agent.ui();
      throw new IllegalStateException("UI verbs require an application UI scope");
    }

    private static Widget widget(
        String type, RuntimeAgent.Scope scope, Metadata metadata, Object label, boolean emitter) {
      var cursor = cursor(scope);
      Object id =
          cursor
              .model()
              .widget(
                  cursor,
                  type,
                  (String) metadata.get("tag"),
                  metadata,
                  label,
                  emitter ? scope : null);
      return new Widget(cursor.model(), id == null ? null : id.toString());
    }

    @Verb(name = "text", producesAgent = "core.widget", description = "Present plain text")
    public static Widget text(RuntimeAgent.Scope scope, Metadata metadata, Object text) {
      return widget("text", scope, metadata, text, false);
    }

    @Verb(
        name = "progress",
        producesAgent = "core.widget",
        description = "Present completion progress")
    public static Widget progress(RuntimeAgent.Scope scope, Metadata metadata, Number value) {
      return widget("progress", scope, metadata, value, false);
    }

    @Verb(
        name = "button",
        executionType = Verb.Type.EMITTER,
        returnsHandle = "core.widget",
        description = "Emit button clicks")
    public static Widget button(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("button", scope, metadata, label, true);
    }

    @Verb(name = "explorer", executionType = Verb.Type.EMITTER, returnsHandle = "core.widget",
        description = "Explore a digital twin with selectable map, timeline, composer and control panel")
    public static Widget explorer(RuntimeAgent.Scope scope, Metadata metadata) {
      return widget("explorer", scope, metadata, null, true);
    }

    @Verb(name = "twinmap", executionType = Verb.Type.EMITTER, returnsHandle = "core.widget",
        description = "Display a digital twin map and emit selections")
    public static Widget twinmap(RuntimeAgent.Scope scope, Metadata metadata) {
      return widget("twinmap", scope, metadata, null, true);
    }

    @Verb(name = "timeline", executionType = Verb.Type.EMITTER, returnsHandle = "core.widget",
        description = "Browse modeled events and select a map period")
    public static Widget timeline(RuntimeAgent.Scope scope, Metadata metadata) {
      return widget("timeline", scope, metadata, null, true);
    }

    @Verb(name = "semanticcomposer", executionType = Verb.Type.EMITTER, returnsHandle = "core.widget",
        description = "Compose and emit a confirmed observable in a digital twin")
    public static Widget semanticcomposer(RuntimeAgent.Scope scope, Metadata metadata) {
      return widget("semanticcomposer", scope, metadata, null, true);
    }

    @Verb(name = "twincontrols", executionType = Verb.Type.EMITTER, returnsHandle = "core.widget",
        description = "Inspect digital twin observations and select their focus or map visibility")
    public static Widget twincontrols(RuntimeAgent.Scope scope, Metadata metadata) {
      return widget("twincontrols", scope, metadata, null, true);
    }

    @Verb(
        name = "checkbox",
        executionType = Verb.Type.EMITTER,
        returnsHandle = "core.widget",
        description = "Emit boolean changes")
    public static Widget checkbox(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("checkbox", scope, metadata, label, true);
    }

    @Verb(
        name = "input",
        executionType = Verb.Type.EMITTER,
        returnsHandle = "core.widget",
        description = "Emit committed text changes")
    public static Widget input(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("input", scope, metadata, label, true);
    }

    @Verb(
        name = "number",
        executionType = Verb.Type.EMITTER,
        returnsHandle = "core.widget",
        description = "Emit numeric changes")
    public static Widget number(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("number", scope, metadata, label, true);
    }

    @Verb(
        name = "select",
        executionType = Verb.Type.EMITTER,
        returnsHandle = "core.widget",
        description = "Emit selected option IDs")
    public static Widget select(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("select", scope, metadata, label, true);
    }

    @Verb(name = "markdown", producesAgent = "core.widget", description = "Present markdown widget")
    public static Widget markdown(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("markdown", scope, metadata, label, false);
    }

    @Verb(name = "image", producesAgent = "core.widget", description = "Present image widget")
    public static Widget image(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("image", scope, metadata, label, false);
    }

    @Verb(name = "icon", producesAgent = "core.widget", description = "Present icon widget")
    public static Widget icon(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("icon", scope, metadata, label, false);
    }

    @Verb(
        name = "separator",
        producesAgent = "core.widget",
        description = "Present separator widget")
    public static Widget separator(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("separator", scope, metadata, label, false);
    }

    @Verb(name = "badge", producesAgent = "core.widget", description = "Present badge widget")
    public static Widget badge(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("badge", scope, metadata, label, false);
    }

    @Verb(name = "spinner", producesAgent = "core.widget", description = "Present spinner widget")
    public static Widget spinner(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("spinner", scope, metadata, label, false);
    }

    @Verb(
        name = "iconbutton",
        executionType = Verb.Type.EMITTER,
        returnsHandle = "core.widget",
        description = "Present iconbutton widget")
    public static Widget iconbutton(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("iconbutton", scope, metadata, label, true);
    }

    @Verb(
        name = "link",
        executionType = Verb.Type.EMITTER,
        returnsHandle = "core.widget",
        description = "Present link widget")
    public static Widget link(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("link", scope, metadata, label, true);
    }

    @Verb(
        name = "switch",
        executionType = Verb.Type.EMITTER,
        returnsHandle = "core.widget",
        description = "Present switch widget")
    public static Widget toggle(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("switch", scope, metadata, label, true);
    }

    @Verb(
        name = "radio",
        executionType = Verb.Type.EMITTER,
        returnsHandle = "core.widget",
        description = "Present radio widget")
    public static Widget radio(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("radio", scope, metadata, label, true);
    }

    @Verb(
        name = "multiselect",
        executionType = Verb.Type.EMITTER,
        returnsHandle = "core.widget",
        description = "Present multiselect widget")
    public static Widget multiselect(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("multiselect", scope, metadata, label, true);
    }

    @Verb(
        name = "textarea",
        executionType = Verb.Type.EMITTER,
        returnsHandle = "core.widget",
        description = "Present textarea widget")
    public static Widget textarea(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("textarea", scope, metadata, label, true);
    }

    @Verb(
        name = "slider",
        executionType = Verb.Type.EMITTER,
        returnsHandle = "core.widget",
        description = "Present slider widget")
    public static Widget slider(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("slider", scope, metadata, label, true);
    }

    @Verb(
        name = "range",
        executionType = Verb.Type.EMITTER,
        returnsHandle = "core.widget",
        description = "Present range widget")
    public static Widget range(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("range", scope, metadata, label, true);
    }

    @Verb(
        name = "date",
        executionType = Verb.Type.EMITTER,
        returnsHandle = "core.widget",
        description = "Present date widget")
    public static Widget date(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("date", scope, metadata, label, true);
    }

    @Verb(
        name = "time",
        executionType = Verb.Type.EMITTER,
        returnsHandle = "core.widget",
        description = "Present time widget")
    public static Widget time(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("time", scope, metadata, label, true);
    }

    @Verb(
        name = "color",
        executionType = Verb.Type.EMITTER,
        returnsHandle = "core.widget",
        description = "Present color widget")
    public static Widget color(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("color", scope, metadata, label, true);
    }

    @Verb(
        name = "submit",
        executionType = Verb.Type.EMITTER,
        returnsHandle = "core.widget",
        description = "Present submit widget")
    public static Widget submit(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("submit", scope, metadata, label, true);
    }

    @Verb(
        name = "reset",
        executionType = Verb.Type.EMITTER,
        returnsHandle = "core.widget",
        description = "Present reset widget")
    public static Widget reset(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("reset", scope, metadata, label, true);
    }

    @Verb(
        name = "list",
        executionType = Verb.Type.EMITTER,
        returnsHandle = "core.widget",
        description = "Present list widget")
    public static Widget list(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("list", scope, metadata, label, true);
    }

    @Verb(
        name = "table",
        executionType = Verb.Type.EMITTER,
        returnsHandle = "core.widget",
        description = "Present table widget")
    public static Widget table(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("table", scope, metadata, label, true);
    }

    @Verb(
        name = "tree",
        executionType = Verb.Type.EMITTER,
        returnsHandle = "core.widget",
        description = "Present tree widget")
    public static Widget tree(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("tree", scope, metadata, label, true);
    }

    @Verb(
        name = "tabs",
        executionType = Verb.Type.EMITTER,
        returnsHandle = "core.widget",
        description = "Present tabs widget")
    public static Widget tabs(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("tabs", scope, metadata, label, true);
    }

    @Verb(
        name = "stepper",
        executionType = Verb.Type.EMITTER,
        returnsHandle = "core.widget",
        description = "Present stepper widget")
    public static Widget stepper(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("stepper", scope, metadata, label, true);
    }

    @Verb(
        name = "pagination",
        executionType = Verb.Type.EMITTER,
        returnsHandle = "core.widget",
        description = "Present pagination widget")
    public static Widget pagination(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("pagination", scope, metadata, label, true);
    }

    @Verb(
        name = "breadcrumbs",
        executionType = Verb.Type.EMITTER,
        returnsHandle = "core.widget",
        description = "Present breadcrumbs widget")
    public static Widget breadcrumbs(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("breadcrumbs", scope, metadata, label, true);
    }

    @Verb(
        name = "upload",
        executionType = Verb.Type.EMITTER,
        returnsHandle = "core.widget",
        description = "Present upload widget")
    public static Widget upload(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("upload", scope, metadata, label, true);
    }

    @Verb(
        name = "download",
        executionType = Verb.Type.EMITTER,
        returnsHandle = "core.widget",
        description = "Present download widget")
    public static Widget download(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("download", scope, metadata, label, true);
    }

    @Verb(
        name = "audio",
        executionType = Verb.Type.EMITTER,
        returnsHandle = "core.widget",
        description = "Present audio widget")
    public static Widget audio(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("audio", scope, metadata, label, true);
    }

    @Verb(
        name = "video",
        executionType = Verb.Type.EMITTER,
        returnsHandle = "core.widget",
        description = "Present video widget")
    public static Widget video(RuntimeAgent.Scope scope, Metadata metadata, String label) {
      return widget("video", scope, metadata, label, true);
    }

    @Verb(name = "file", description = "Create an instance-owned bounded file handle")
    public static Object file(
        RuntimeAgent.Scope scope, String name, String content, String mediaType) {
      return cursor(scope)
          .model()
          .createFile(
              null, name, mediaType, content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    @Verb(name = "readfile", description = "Read an instance-owned file handle as bytes")
    public static Object readfile(RuntimeAgent.Scope scope, String handle) {
      return cursor(scope).model().file(handle).bytes().clone();
    }

    @Verb(
        name = "widget",
        producesAgent = "core.widget",
        description = "Get a handle to a tagged widget or container")
    public static Widget reference(RuntimeAgent.Scope scope, String tag) {
      var cursor = cursor(scope);
      Object id = cursor.model().control(cursor, "reference", tag, null);
      return new Widget(cursor.model(), id == null ? null : id.toString());
    }

    private static Object control(
        RuntimeAgent.Scope scope, String command, String tag, Object value) {
      var cursor = cursor(scope);
      return cursor.model().control(cursor, command, tag, value);
    }

    @Verb(name = "get", description = "Read the server-side widget value")
    public static Object get(RuntimeAgent.Scope scope, String tag) {
      return control(scope, "get", tag, null);
    }

    @Verb(name = "set", description = "Set a widget value without firing user input")
    public static void set(RuntimeAgent.Scope scope, String tag, Object value) {
      control(scope, "set", tag, value);
    }

    @Verb(name = "show", description = "Show a tagged UI element")
    public static void show(RuntimeAgent.Scope scope, String tag) {
      control(scope, "show", tag, null);
    }

    @Verb(name = "hide", description = "Hide a tagged UI element")
    public static void hide(RuntimeAgent.Scope scope, String tag) {
      control(scope, "hide", tag, null);
    }

    @Verb(name = "enable", description = "Enable a tagged UI element")
    public static void enable(RuntimeAgent.Scope scope, String tag) {
      control(scope, "enable", tag, null);
    }

    @Verb(name = "disable", description = "Disable a tagged UI element")
    public static void disable(RuntimeAgent.Scope scope, String tag) {
      control(scope, "disable", tag, null);
    }

    @Verb(name = "close", description = "Close a tagged surface")
    public static void close(RuntimeAgent.Scope scope, String tag) {
      control(scope, "close", tag, null);
    }

    @Verb(name = "remove", description = "Remove a tagged element and its emitters")
    public static void remove(RuntimeAgent.Scope scope, String tag) {
      control(scope, "remove", tag, null);
    }

    @Verb(name = "style", description = "Apply portable style properties")
    public static void style(RuntimeAgent.Scope scope, String tag, Map<String, Object> properties) {
      control(scope, "style", tag, properties);
    }

    @Verb(
        name = "mount",
        description = "Mount a named @panel or @window action in a tagged container")
    public static void mount(
        RuntimeAgent.Scope scope,
        String target,
        String instance,
        String action,
        List<?> arguments) {
      if (!(scope instanceof AgentScope agent))
        throw new IllegalStateException("UI scope required");
      agent.uiOwner().mountUi(agent, target, instance, action, arguments);
    }

    @Verb(name = "clear", description = "Remove a tagged container's children and their bindings")
    public static void clear(RuntimeAgent.Scope scope, String tag) {
      control(scope, "clear", tag, null);
    }
  }

  /**
   * A server-local reference to one widget's emitter, not an emitter itself. Subscriptions observe
   * the existing widget; neither copying this handle nor invoking a control creates another node.
   * The opaque identity cannot be rebound to a successor that happens to reuse the original tag.
   */
  @Actor(name = "widget", description = "Addressable application UI widget")
  public static final class Widget {
    private final org.integratedmodelling.klab.runtime.kactors.view.ApplicationUiModel model;
    private final String id;

    private Widget(
        org.integratedmodelling.klab.runtime.kactors.view.ApplicationUiModel model, String id) {
      this.model = model;
      this.id = id;
    }

    private Object control(String command, Object value) {
      return model.controlNode(id, command, value);
    }

    @Verb(
        name = "events",
        executionType = Verb.Type.EMITTER,
        description = "Subscribe to the widget's typed input events")
    public void events(RuntimeAgent.Scope scope) {
      model.subscribe(id, scope);
    }

    @Verb(name = "get", description = "Read the canonical widget value")
    public Object get() {
      return control("get", null);
    }

    @Verb(name = "set", description = "Set the value without emitting input")
    public void set(Object value) {
      control("set", value);
    }

    @Verb(name = "gettext", description = "Read the displayed text or label")
    public Object gettext() {
      return control("gettext", null);
    }

    @Verb(name = "settext", description = "Set the displayed text or label")
    public void settext(String text) {
      control("text", text);
    }

    @Verb(name = "enabled", description = "Set enabled state")
    public void enabled(boolean enabled) {
      control(enabled ? "enable" : "disable", null);
    }

    @Verb(name = "visible", description = "Set visibility")
    public void visible(boolean visible) {
      control(visible ? "show" : "hide", null);
    }

    @Verb(name = "show", description = "Show the widget")
    public void show() {
      control("show", null);
    }

    @Verb(name = "hide", description = "Hide the widget")
    public void hide() {
      control("hide", null);
    }

    @Verb(name = "enable", description = "Enable interaction")
    public void enable() {
      control("enable", null);
    }

    @Verb(name = "disable", description = "Disable interaction")
    public void disable() {
      control("disable", null);
    }

    @Verb(name = "close", description = "Close a surface")
    public void close() {
      control("close", null);
    }

    @Verb(name = "remove", description = "Remove the widget and dispose its emitters")
    public void remove() {
      control("remove", null);
    }

    @Verb(name = "clear", description = "Clear container children")
    public void clear() {
      control("clear", null);
    }

    @Verb(name = "style", description = "Update validated layout and widget options")
    public void style(Map<String, Object> properties) {
      control("style", properties);
    }

    @Verb(name = "readonly", description = "Set read-only state")
    public void readonly(boolean readonly) {
      style(Map.of("readonly", readonly));
    }

    @Verb(name = "loading", description = "Set loading state")
    public void loading(boolean loading) {
      style(Map.of("loading", loading));
    }

    @Verb(name = "options", description = "Replace stable choice or navigation options")
    public void options(List<?> options) {
      if (!Set.of("select", "radio", "multiselect", "tabs", "stepper", "breadcrumbs")
          .contains(control("type", null)))
        throw new IllegalArgumentException("Options require a choice or navigation widget");
      style(Map.of("options", options));
    }

    @Verb(name = "items", description = "Replace collection items")
    public void items(List<?> items) {
      if (!Set.of("list", "table", "tree").contains(control("type", null)))
        throw new IllegalArgumentException("Items require a collection widget");
      style(Map.of("items", items));
    }

    @Verb(
        name = "file",
        producesAgent = "core.ui_file",
        description = "Reference the currently selected uploaded/downloadable file")
    public UiFile file() {
      var handle = (Map<?, ?>) control("file", null);
      return new UiFile(model, handle.get("id").toString());
    }

    @Verb(
        name = "source",
        description = "Set a downloader's source from a widget, UI file reference or handle map")
    public void source(Object source) {
      Object handle;
      if (source instanceof Widget widget) {
        if (widget.model != model)
          throw new IllegalArgumentException("File source belongs to another application");
        handle = widget.control("file", null);
      } else if (source instanceof UiFile file) {
        if (file.model != model)
          throw new IllegalArgumentException("File source belongs to another application");
        handle = file.metadata();
      } else if (source instanceof Map<?, ?>) handle = source;
      else
        throw new IllegalArgumentException(
            "File source must be an upload/download widget, UI file reference or opaque handle map");
      control("source", handle);
    }

    @Verb(
        name = "content",
        producesAgent = "core.ui_file",
        description = "Generate UTF-8 download content and return its file reference")
    public UiFile content(String name, String text, String mediaType) {
      var handle = model.downloadContent(id, name, text, mediaType);
      return new UiFile(model, handle.get("id").toString());
    }

    @Verb(name = "exists", description = "Whether the original widget is still alive")
    public boolean exists() {
      return Boolean.TRUE.equals(control("exists", null));
    }
  }

  /** An opaque application-owned file capability, separate from core.file filesystem agents. */
  @Actor(name = "ui_file", description = "Bounded in-memory application file")
  public static final class UiFile {
    private final org.integratedmodelling.klab.runtime.kactors.view.ApplicationUiModel model;
    private final String id;

    private UiFile(
        org.integratedmodelling.klab.runtime.kactors.view.ApplicationUiModel model, String id) {
      this.model = model;
      this.id = id;
    }

    @Verb(name = "metadata", description = "Get the opaque JSON handle metadata")
    public Map<String, Object> metadata() {
      return model.fileMetadata(id);
    }

    @Verb(name = "name", description = "Get the original filename")
    public String name() {
      return metadata().get("name").toString();
    }

    @Verb(name = "type", description = "Get the claimed MIME type")
    public String type() {
      return metadata().get("mediaType").toString();
    }

    @Verb(name = "size", description = "Get file size in bytes")
    public long size() {
      return ((Number) metadata().get("size")).longValue();
    }

    @Verb(name = "bytes", description = "Read a defensive byte-array copy on the server")
    public byte[] bytes() {
      metadata();
      try {
        return model.file(id).bytes();
      } catch (IllegalArgumentException expired) {
        throw new IllegalStateException("UI file handle is no longer valid", expired);
      }
    }

    @Verb(name = "text", description = "Read validated UTF-8 text on the server")
    public String text() {
      try {
        return java.nio.charset.StandardCharsets.UTF_8
            .newDecoder()
            .decode(java.nio.ByteBuffer.wrap(bytes()))
            .toString();
      } catch (java.nio.charset.CharacterCodingException invalid) {
        throw new IllegalArgumentException("UI file is not valid UTF-8 text", invalid);
      }
    }

    @Verb(name = "exists", description = "Whether these file bytes are still retained")
    public boolean exists() {
      return model.fileExists(id);
    }
  }

  /** Stable coordinates only: no service, credentials or document bean is checkpointed. */
  public interface ProjectReference {
    Map<String, Object> checkpointReference();
  }

  private static UserScope participant(RuntimeAgent.Scope scope) {
    if (scope != null
        && scope.getAgent() instanceof RuntimeAgentBase runtime
        && runtime.checkpointParticipant() != null) return runtime.checkpointParticipant();
    if (scope != null && scope.getScope() instanceof UserScope user) return user;
    if (scope != null && scope.getScope() != null) {
      var user =
          scope
              .getScope()
              .getParentScope(
                  org.integratedmodelling.klab.api.scope.Scope.Type.USER, UserScope.class);
      if (user != null) return user;
    }
    throw new KlabIllegalStateException("Project actors require an authenticated user scope");
  }

  private static ResourcesService projectService(String id, String project, UserScope user) {
    var services = new LinkedHashSet<>(user.getServices(ResourcesService.class));
    var preferred = user.getService(ResourcesService.class);
    if (preferred != null) services.add(preferred);
    for (var service : services) {
      if (id != null && !id.isBlank() && !id.equals(service.serviceId())) continue;
      var info = service.info(project, KlabAsset.KnowledgeClass.PROJECT, ResourceInfo.class, user);
      if (info != null && info.getKnowledgeClass() == KlabAsset.KnowledgeClass.PROJECT)
        return service;
    }
    throw new KlabIllegalStateException("Project Resources service is unavailable: " + project);
  }

  private static List<ResourceSet> projectChanges(List<ResourceSet> changes) {
    if (changes == null) throw new KlabIllegalStateException("No project operation response");
    for (var change : changes)
      if (org.integratedmodelling.common.utils.Utils.Notifications.hasErrors(
          change.getNotifications()))
        throw new KlabIllegalStateException(
            "Project operation failed: " + change.getNotifications());
    return changes;
  }

  @Actor(name = "document", description = "Common ancestor of project document handles")
  public static class Document implements ProjectReference {
    protected final String urn, project, serviceId;
    protected final KlabAsset.KnowledgeClass kind;

    protected Document(
        String urn, String project, String serviceId, KlabAsset.KnowledgeClass kind) {
      this.urn = Objects.requireNonNull(urn);
      this.project = Objects.requireNonNull(project);
      this.serviceId = serviceId;
      this.kind = kind;
    }

    @AgentAdapter
    @Verb(
        name = "wrap",
        producesAgent = "core.document",
        description = "Wrap a project document by its stable coordinates")
    public static Document wrap(KlabDocument<?> document) {
      return documentReference(
          document.getUrn(),
          document.getProjectName(),
          document.getServiceId(),
          KlabAsset.classify(document));
    }

    public static Document documentReference(
        String urn, String project, String service, KlabAsset.KnowledgeClass kind) {
      return switch (kind) {
        case ONTOLOGY -> new Ontology(urn, project, service);
        case NAMESPACE -> new Namespace(urn, project, service);
        case OBSERVATION_STRATEGY_DOCUMENT -> new StrategyDocument(urn, project, service);
        case BEHAVIOR, APPLICATION, SCRIPT, TESTCASE, COMPONENT ->
            new BehaviorDocument(urn, project, service, kind);
        default -> throw new IllegalArgumentException("Not a document knowledge class: " + kind);
      };
    }

    @Verb(name = "urn", description = "Stable document URN")
    public String urn() {
      return urn;
    }

    @Verb(name = "project", producesAgent = "core.project", description = "The containing project")
    public Project project() {
      return new Project(project, serviceId);
    }

    @Verb(name = "kind", description = "Document knowledge class")
    public String kind() {
      return kind.name();
    }

    @Verb(
        name = "read",
        description = "Retrieve current document with the participant's permissions")
    public KlabDocument<?> read(RuntimeAgent.Scope scope) {
      var owner = project();
      var user = participant(scope);
      var service = owner.authorize(scope, CRUDOperation.READ);
      var type =
          kind == KlabAsset.KnowledgeClass.COMPONENT ? KActorsBehavior.class : kind.getAssetClass();
      var value = service.retrieve(urn, type, user);
      if (!(value instanceof KlabDocument<?> document)
          || !project.equals(document.getProjectName()))
        throw new KlabIllegalStateException(
            "Document is missing or belongs to another project: " + urn);
      return document;
    }

    @Verb(name = "source", description = "Current source code")
    public String source(RuntimeAgent.Scope scope) {
      return read(scope).getSourceCode();
    }

    @Verb(name = "version", description = "Current authored version")
    public String version(RuntimeAgent.Scope scope) {
      return Objects.toString(read(scope).getVersion(), "");
    }

    @Verb(name = "statements", description = "Current document statements")
    public List<?> statements(RuntimeAgent.Scope scope) {
      return read(scope).getStatements();
    }

    @Verb(name = "notifications", description = "Document validation notifications")
    public Collection<?> notifications(RuntimeAgent.Scope scope) {
      return read(scope).getNotifications();
    }

    @Verb(name = "imports", description = "Imported document namespaces")
    public Set<String> imports(RuntimeAgent.Scope scope) {
      return read(scope).importedNamespaces(false);
    }

    @Verb(name = "update", description = "Replace document source using the project CRUD API")
    public List<ResourceSet> update(RuntimeAgent.Scope scope, String source) {
      return project()
          .writeDocument(scope, kind.name(), urn, source, ResourcesService.SubmissionMode.UPDATE);
    }

    @Verb(name = "delete", description = "Delete this document using the project CRUD API")
    public List<ResourceSet> delete(RuntimeAgent.Scope scope) {
      return project().deleteDocument(scope, kind.name(), urn);
    }

    public Map<String, Object> checkpointReference() {
      return Map.of(
          "$klabProjectActor",
          1,
          "kind",
          kind.name(),
          "urn",
          urn,
          "project",
          project,
          "serviceId",
          Objects.toString(serviceId, ""));
    }
  }

  @Actor(name = "ontology", description = "Ontology document, inheriting core.document")
  public static final class Ontology extends Document {
    private Ontology(String urn, String project, String service) {
      super(urn, project, service, KlabAsset.KnowledgeClass.ONTOLOGY);
    }

    @AgentAdapter
    @Verb(name = "wrap", producesAgent = "core.ontology", description = "Wrap an ontology")
    public static Ontology wrap(KlabDocument<?> value) {
      if (!(value instanceof KimOntology)) throw new IllegalArgumentException("Expected ontology");
      return (Ontology) Document.wrap(value);
    }

    @Verb(name = "domain", description = "Ontology domain concept")
    public KimConcept domain(RuntimeAgent.Scope scope) {
      return ((KimOntology) read(scope)).getDomain();
    }
  }

  @Actor(name = "namespace", description = "Model namespace document, inheriting core.document")
  public static final class Namespace extends Document {
    private Namespace(String urn, String project, String service) {
      super(urn, project, service, KlabAsset.KnowledgeClass.NAMESPACE);
    }

    @AgentAdapter
    @Verb(name = "wrap", producesAgent = "core.namespace", description = "Wrap a namespace")
    public static Namespace wrap(KlabDocument<?> value) {
      if (!(value instanceof KimNamespace))
        throw new IllegalArgumentException("Expected namespace");
      return (Namespace) Document.wrap(value);
    }

    @Verb(name = "scenario", description = "Whether this namespace is a scenario")
    public boolean scenario(RuntimeAgent.Scope scope) {
      return ((KimNamespace) read(scope)).isScenario();
    }
  }

  @Actor(
      name = "strategy_document",
      description = "Observation strategies, inheriting core.document")
  public static final class StrategyDocument extends Document {
    private StrategyDocument(String urn, String project, String service) {
      super(urn, project, service, KlabAsset.KnowledgeClass.OBSERVATION_STRATEGY_DOCUMENT);
    }

    @AgentAdapter
    @Verb(
        name = "wrap",
        producesAgent = "core.strategy_document",
        description = "Wrap observation strategies")
    public static StrategyDocument wrap(KlabDocument<?> value) {
      if (!(value instanceof KimObservationStrategyDocument))
        throw new IllegalArgumentException("Expected strategy document");
      return (StrategyDocument) Document.wrap(value);
    }

    @Verb(name = "coverage", description = "Strategy document coverage specification")
    public Map<String, Object> coverage(RuntimeAgent.Scope scope) {
      return ((KimObservationStrategyDocument) read(scope)).getCoverage();
    }
  }

  @Actor(
      name = "behavior_document",
      description = "k.Actors source document, inheriting core.document")
  public static final class BehaviorDocument extends Document {
    private BehaviorDocument(
        String urn, String project, String service, KlabAsset.KnowledgeClass kind) {
      super(urn, project, service, kind);
    }

    @AgentAdapter
    @Verb(
        name = "wrap",
        producesAgent = "core.behavior_document",
        description = "Wrap k.Actors source")
    public static BehaviorDocument wrap(KlabDocument<?> value) {
      if (!(value instanceof KActorsBehavior))
        throw new IllegalArgumentException("Expected behavior document");
      return (BehaviorDocument) Document.wrap(value);
    }

    @Verb(name = "category", description = "k.Actors behavior category")
    public String category(RuntimeAgent.Scope scope) {
      return ((KActorsBehavior) read(scope)).getBehaviorType().name();
    }
  }

  @Actor(
      name = "project",
      description = "Permission-checked k.LAB project CRUD and additional material")
  public static final class Project implements ProjectReference {
    private final String urn, serviceId;

    public Project(String urn, String serviceId) {
      this.urn = Objects.requireNonNull(urn);
      this.serviceId = serviceId;
    }

    @AgentAdapter
    @Verb(
        name = "wrap",
        producesAgent = "core.project",
        description = "Wrap a project using stable coordinates")
    public static Project wrap(
        org.integratedmodelling.klab.api.knowledge.organization.Project value) {
      return new Project(value.getUrn(), value.getServiceId());
    }

    private ResourcesService authorize(RuntimeAgent.Scope scope, CRUDOperation permission) {
      var user = participant(scope);
      var service = projectService(serviceId, urn, user);
      var info = service.info(urn, KlabAsset.KnowledgeClass.PROJECT, ResourceInfo.class, user);
      if (info == null
          || info.getPermissions() == null
          || !(info.getPermissions().contains(permission)
              || info.getPermissions().contains(CRUDOperation.ADMINISTER)))
        throw new org.integratedmodelling.klab.api.exceptions.KlabResourceAccessException(
            "Project " + urn + " requires " + permission);
      return service;
    }

    @Verb(name = "urn", description = "Project URN")
    public String urn() {
      return urn;
    }

    @Verb(name = "read", description = "Retrieve current project")
    public org.integratedmodelling.klab.api.knowledge.organization.Project read(
        RuntimeAgent.Scope scope) {
      return authorize(scope, CRUDOperation.READ)
          .retrieve(
              urn,
              org.integratedmodelling.klab.api.knowledge.organization.Project.class,
              participant(scope));
    }

    @Verb(name = "documents", description = "Current document handles in this project")
    public List<Document> documents(RuntimeAgent.Scope scope) {
      var value = read(scope);
      var result = new ArrayList<Document>();
      value.getOntologies().forEach(document -> result.add(Document.wrap(document)));
      value.getNamespaces().forEach(document -> result.add(Document.wrap(document)));
      value.getObservationStrategies().forEach(document -> result.add(Document.wrap(document)));
      value.getBehaviors().forEach(document -> result.add(Document.wrap(document)));
      value.getScripts().forEach(document -> result.add(Document.wrap(document)));
      value.getApps().forEach(document -> result.add(Document.wrap(document)));
      value.getTestCases().forEach(document -> result.add(Document.wrap(document)));
      return result;
    }

    @Verb(name = "settings", description = "Current project settings")
    public org.integratedmodelling.klab.api.settings.ProjectSettings settings(
        RuntimeAgent.Scope scope) {
      return read(scope).getSettings();
    }

    @Verb(
        name = "update_settings",
        description = "Replace settings through the existing locked-project API")
    public List<ResourceSet> updateSettings(
        RuntimeAgent.Scope scope,
        String workspace,
        org.integratedmodelling.klab.api.settings.ProjectSettings settings) {
      var service = authorize(scope, CRUDOperation.UPDATE);
      var value = new org.integratedmodelling.klab.api.knowledge.organization.impl.ProjectImpl();
      value.setUrn(workspace + "/" + urn);
      value.setManifest(null);
      value.setSettings(settings);
      return projectChanges(
          service.submit(value, ResourcesService.SubmissionMode.REPLACE, participant(scope)));
    }

    @Verb(name = "delete", description = "Delete this project through the Resources API")
    public List<ResourceSet> delete(RuntimeAgent.Scope scope) {
      return projectChanges(
          authorize(scope, CRUDOperation.DELETE)
              .delete(urn, KlabAsset.KnowledgeClass.PROJECT, participant(scope)));
    }

    @Verb(name = "permissions", description = "Current participant's effective project privileges")
    public Set<CRUDOperation> permissions(RuntimeAgent.Scope scope) {
      var user = participant(scope);
      return Set.copyOf(
          projectService(serviceId, urn, user)
              .info(urn, KlabAsset.KnowledgeClass.PROJECT, ResourceInfo.class, user)
              .getPermissions());
    }

    @Verb(name = "lock", description = "Acquire the existing project editing lock")
    public boolean lock(RuntimeAgent.Scope scope) {
      return authorize(scope, CRUDOperation.UPDATE).lockProject(urn, participant(scope));
    }

    @Verb(name = "unlock", description = "Release the participant's editing lock")
    public boolean unlock(RuntimeAgent.Scope scope) {
      return authorize(scope, CRUDOperation.UPDATE).unlockProject(urn, participant(scope));
    }

    @Verb(
        name = "document",
        producesAgent = "core.document",
        description = "Bind a document kind and URN within this project")
    public Document document(RuntimeAgent.Scope scope, String kind, String name) {
      authorize(scope, CRUDOperation.READ);
      var value =
          Document.documentReference(
              name,
              urn,
              serviceId,
              KlabAsset.KnowledgeClass.valueOf(kind.toUpperCase(Locale.ROOT)));
      value.read(scope);
      return value;
    }

    @Verb(
        name = "create_document",
        description = "Create a document from source; kind is a document knowledge class")
    public List<ResourceSet> createDocument(
        RuntimeAgent.Scope scope, String kind, String name, String source) {
      return writeDocument(scope, kind, name, source, ResourcesService.SubmissionMode.ADD);
    }

    @Verb(name = "update_document", description = "Update a document from source")
    public List<ResourceSet> updateDocument(
        RuntimeAgent.Scope scope, String kind, String name, String source) {
      return writeDocument(scope, kind, name, source, ResourcesService.SubmissionMode.UPDATE);
    }

    private List<ResourceSet> writeDocument(
        RuntimeAgent.Scope scope,
        String kind,
        String name,
        String source,
        ResourcesService.SubmissionMode mode) {
      var service =
          authorize(
              scope,
              mode == ResourcesService.SubmissionMode.ADD
                  ? CRUDOperation.CREATE
                  : CRUDOperation.UPDATE);
      var type = KlabAsset.KnowledgeClass.valueOf(kind.toUpperCase(Locale.ROOT));
      org.integratedmodelling.klab.api.lang.kim.impl.KlabDocumentImpl<?> value =
          switch (type) {
            case ONTOLOGY -> new org.integratedmodelling.klab.api.lang.kim.impl.KimOntologyImpl();
            case NAMESPACE -> new org.integratedmodelling.klab.api.lang.kim.impl.KimNamespaceImpl();
            case OBSERVATION_STRATEGY_DOCUMENT ->
                new org.integratedmodelling.klab.api.lang.kim.impl.KimObservationStrategiesImpl();
            case BEHAVIOR, APPLICATION, SCRIPT, TESTCASE, COMPONENT -> {
              var behavior =
                  new org.integratedmodelling.klab.api.lang.kactors.impl.KActorsBehaviorImpl();
              behavior.setBehaviorType(
                  switch (type) {
                    case APPLICATION -> KActorsBehavior.Type.APP;
                    case SCRIPT -> KActorsBehavior.Type.SCRIPT;
                    case TESTCASE -> KActorsBehavior.Type.UNITTEST;
                    case COMPONENT -> KActorsBehavior.Type.COMPONENT;
                    default -> KActorsBehavior.Type.BEHAVIOR;
                  });
              yield behavior;
            }
            default ->
                throw new IllegalArgumentException("Not a document knowledge class: " + kind);
          };
      value.setUrn(name);
      value.setProjectName(urn);
      value.setSourceCode(source);
      return projectChanges(service.submit(value, mode, participant(scope)));
    }

    @Verb(
        name = "delete_document",
        description = "Delete a project document; requires DELETE and the project lock")
    public List<ResourceSet> deleteDocument(RuntimeAgent.Scope scope, String kind, String name) {
      var type = KlabAsset.KnowledgeClass.valueOf(kind.toUpperCase(Locale.ROOT));
      Document.documentReference(name, urn, serviceId, type);
      if (name.contains("/")) throw new IllegalArgumentException("Use an unqualified document URN");
      return projectChanges(
          authorize(scope, CRUDOperation.DELETE)
              .delete(urn + "/" + name, type, participant(scope)));
    }

    @Verb(
        name = "material",
        description = "Read additional material; UPDATE_METADATA also grants material reads")
    public byte[] material(RuntimeAgent.Scope scope, String path) {
      var permissions = permissions(scope);
      var service =
          authorize(
              scope,
              permissions.contains(CRUDOperation.READ)
                  ? CRUDOperation.READ
                  : CRUDOperation.UPDATE_METADATA);
      var value =
          service.retrieve(
              new ProjectMaterial(urn, path, null).getUrn(),
              ProjectMaterial.class,
              participant(scope));
      return value == null ? null : value.getContent();
    }

    @Verb(
        name = "write_material",
        description = "Create or update arbitrary bytes under a canonical relative path")
    public List<ResourceSet> writeMaterial(RuntimeAgent.Scope scope, String path, byte[] bytes) {
      return projectChanges(
          authorize(scope, CRUDOperation.UPDATE_METADATA)
              .submit(
                  new ProjectMaterial(urn, path, bytes),
                  ResourcesService.SubmissionMode.CREATE_OR_UPDATE,
                  participant(scope)));
    }

    @Verb(name = "write_text", description = "Create or update UTF-8 additional material")
    public List<ResourceSet> writeText(RuntimeAgent.Scope scope, String path, String text) {
      return writeMaterial(scope, path, text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    @Verb(
        name = "delete_material",
        description = "Delete additional material; requires DELETE, not UPDATE_METADATA")
    public List<ResourceSet> deleteMaterial(RuntimeAgent.Scope scope, String path) {
      return projectChanges(
          authorize(scope, CRUDOperation.DELETE)
              .delete(
                  new ProjectMaterial(urn, path, null).getUrn(),
                  KlabAsset.KnowledgeClass.ADDITIONAL_MATERIAL,
                  participant(scope)));
    }

    public Map<String, Object> checkpointReference() {
      return Map.of(
          "$klabProjectActor",
          1,
          "kind",
          "PROJECT",
          "urn",
          urn,
          "serviceId",
          Objects.toString(serviceId, ""));
    }
  }

  public static ProjectReference restoreProjectReference(Map<?, ?> reference) {
    var kind = KlabAsset.KnowledgeClass.valueOf((String) reference.get("kind"));
    String urn = (String) reference.get("urn"), service = (String) reference.get("serviceId");
    return kind == KlabAsset.KnowledgeClass.PROJECT
        ? new Project(urn, service)
        : Document.documentReference(urn, (String) reference.get("project"), service, kind);
  }

  /**
   * Universal Java behavior inherited implicitly by every k.Actors behavior.
   *
   * <p>The compiler binds an instance of this class to the recipient of a self/agent call. This
   * keeps the base contract in the ordinary Java actor catalog while ensuring that messages are
   * sent by the calling runtime agent rather than by a detached serialized handle.
   *
   * <p>Because the validator runs before compilation, any new verb should be declared in
   * RuntimeAgent.java explicitly for them to be recognized. TODO we should use the agent descriptor
   * or reflection once to retrieve them.
   */
  @Actor(
      name = "agent",
      description =
          "The universal agent contract. Every k.Actors behavior implicitly inherits these verbs.")
  public static final class Agent {

    private final Object target;

    public Agent(Object target) {
      this.target = target;
    }

    @Verb(
        name = "new",
        executionType = Verb.Type.FUNCTION,
        description =
            "Construction contract implemented by behavior and Java actor specifications.")
    public Object newAgent(RuntimeAgent.Scope scope, Object... arguments) {
      throw new IllegalStateException(
          "The core.agent new verb requires a behavior or Java actor specification");
    }

    @Verb(
        name = "tell",
        executionType = Verb.Type.FUNCTION,
        returns = Void.class,
        description = "Send one custom message to this agent.")
    public void tell(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "class", description = "Custom message class", constant = true)
            Constant messageClass,
        @Verb.Argument(name = "payload", description = "Serializable message payload")
            Object payload) {
      runtime(scope).tellAgentValue(target, messageClass, payload);
    }

    @Verb(
        name = "duration",
        executionType = Verb.Type.FUNCTION,
        returns = TimeDuration.class,
        description =
            "Convert a temporal quantity into a `TimeDuration` for scheduling or request timeouts.")
    public static TimeDuration duration(Quantity time) {
      Objects.requireNonNull(time, "quantity");
      return TimeDuration.of(time);
    }

    @Verb(
        name = "ask",
        executionType = Verb.Type.SUPPLIER,
        description = "Send a correlated custom message and supply its response.")
    public CompletableFuture<Object> ask(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "class", description = "Custom message class", constant = true)
            Constant messageClass,
        @Verb.Argument(name = "payload", description = "Serializable request payload")
            Object payload,
        @Verb.Argument(
                name = "timeout",
                description = "Temporal timeout, null for the runtime default, or false to disable",
                optional = true)
            Object timeout) {
      return runtime(scope).askAgentValue(target, messageClass, payload, timeout);
    }

    @Verb(
        name = "name",
        executionType = Verb.Type.FUNCTION,
        returns = String.class,
        description = "Return this agent's non-unique display name.")
    public String name(RuntimeAgent.Scope scope) {
      return runtime(scope).agentName(target);
    }

    @Verb(
        name = "urn",
        executionType = Verb.Type.FUNCTION,
        returns = String.class,
        description = "Return this agent's runtime-wide unique URN.")
    public String urn(RuntimeAgent.Scope scope) {
      return runtime(scope).agentUrn(target);
    }

    private RuntimeAgentBase runtime(RuntimeAgent.Scope scope) {
      if (scope == null || !(scope.getAgent() instanceof RuntimeAgentBase runtime)) {
        throw new IllegalStateException("core.agent requires a generated runtime agent scope");
      }
      return runtime;
    }
  }

  /**
   * Static actor class methods map to static actors. They must be declared (although these core
   * ones may be automatically linked, TBD). It should be illegal to use a constructor if there are
   * only static methods annotated with @Verb.
   */
  @Actor(
      name = "console",
      description =
          "A static actor that prints to whatever console was configured for the agent. All methods are static and can be called directly without instantiating the actor.")
  public static class Console {

    @Verb(
        name = "println",
        executionType = Verb.Type.FUNCTION,
        returns = Void.class,
        description =
            "Print the rendered messages to the configured standard-output console, followed by a line separator.")
    public static void println(RuntimeAgent.Scope scope, Object... messages) {
      write(
          scope, RuntimeAgent.ConsoleMessageType.STDOUT, render(messages) + System.lineSeparator());
    }

    @Verb(
        name = "print",
        executionType = Verb.Type.FUNCTION,
        returns = Void.class,
        description =
            "Print the rendered messages to the configured standard-output console without adding a line separator.")
    public static void print(RuntimeAgent.Scope scope, Object... messages) {
      write(scope, RuntimeAgent.ConsoleMessageType.STDOUT, render(messages));
    }

    @Verb(
        name = "format",
        executionType = Verb.Type.FUNCTION,
        returns = Void.class,
        description =
            "Print text formatted with Java `String.format` to the standard-output console without adding a line separator.")
    public static void format(RuntimeAgent.Scope scope, String format, Object... args) {
      write(scope, RuntimeAgent.ConsoleMessageType.STDOUT, String.format(format, args));
    }

    @Verb(
        name = "printf",
        executionType = Verb.Type.FUNCTION,
        returns = Void.class,
        description =
            "Alias for `format`: print Java-formatted text to the standard-output console without adding a line separator.")
    public static void printf(RuntimeAgent.Scope scope, String format, Object... args) {
      format(scope, format, args);
    }

    @Verb(
        name = "error",
        executionType = Verb.Type.FUNCTION,
        returns = Void.class,
        description =
            "Print the rendered messages to the configured standard-error console without adding a line separator.")
    public static void error(RuntimeAgent.Scope scope, Object... messages) {
      write(scope, RuntimeAgent.ConsoleMessageType.STDERR, render(messages));
    }

    @Verb(
        name = "errorln",
        executionType = Verb.Type.FUNCTION,
        returns = Void.class,
        description =
            "Print the rendered messages to the configured standard-error console, followed by a line separator.")
    public static void errorln(RuntimeAgent.Scope scope, Object... messages) {
      write(
          scope, RuntimeAgent.ConsoleMessageType.STDERR, render(messages) + System.lineSeparator());
    }

    @Verb(
        name = "errorf",
        executionType = Verb.Type.FUNCTION,
        returns = Void.class,
        description =
            "Print text formatted with Java `String.format` to the standard-error console without adding a line separator.")
    public static void errorf(RuntimeAgent.Scope scope, String format, Object... args) {
      write(scope, RuntimeAgent.ConsoleMessageType.STDERR, String.format(format, args));
    }

    @Verb(
        name = "flush",
        executionType = Verb.Type.FUNCTION,
        returns = Void.class,
        description = "Flush the configured agent console.")
    public static void flush(RuntimeAgent.Scope scope) {
      scope.getPrintWriter().flush();
    }

    private static String render(Object... messages) {
      if (messages == null || messages.length == 0) {
        return "";
      }
      var builder = new StringBuilder();
      for (var message : messages) {
        builder.append(String.valueOf(message));
      }
      return builder.toString();
    }

    private static void write(
        RuntimeAgent.Scope scope, RuntimeAgent.ConsoleMessageType stream, String text) {
      boolean delivered =
          scope.getAgent() instanceof RuntimeAgentBase runtime
              ? runtime.sendToConsole(scope, stream, text)
              : scope.getAgent().sendToConsole(stream, text);
      if (!delivered) {
        if (stream == RuntimeAgent.ConsoleMessageType.STDERR) {
          System.err.print(text);
          System.err.flush();
        } else {
          scope.getPrintWriter().print(text);
          scope.getPrintWriter().flush();
        }
      }
    }
  }

  /** Local filesystem operations and immutable path handles; see docs/AGENTS_REFERENCE.md. */
  @Actor(name = "file", description = "Local file operations and bound file paths")
  public static class File {
    private final java.nio.file.Path path;

    /** Catalog instance; access verbs require a handle returned by new. */
    public File() {
      this.path = null;
    }

    private File(java.nio.file.Path path) {
      this.path = path;
    }

    @Verb(
        name = "new",
        executionType = Verb.Type.FUNCTION,
        returns = File.class,
        producesAgent = "core.file",
        description =
            "Create a `core.file` handle for a normalized absolute local path or `file:` URI. Relative paths use the host working directory; this does not create a file.")
    public static File create(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "path",
                description =
                    "Local path or file: URI; relative paths use the host working directory")
            String path) {
      return new File(CoreIoSupport.path(path));
    }

    @Verb(
        name = "inspect",
        executionType = Verb.Type.FUNCTION,
        returns = Map.class,
        description =
            "Return local path metadata: `path`, `name`, `exists`, `file`, `directory`, `readable`, `writable`, `size`, and `modified` (epoch milliseconds, or null if absent).")
    public static Map<String, Object> inspect(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "path",
                description =
                    "Local path or file: URI; relative paths use the host working directory")
            String path) {
      return CoreIoSupport.fileInfo(CoreIoSupport.path(path));
    }

    @Verb(
        name = "exists",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description = "Return whether the local path exists, following symbolic links.")
    public static boolean exists(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "path",
                description =
                    "Local path or file: URI; relative paths use the host working directory")
            String path) {
      return java.nio.file.Files.exists(CoreIoSupport.path(path));
    }

    @Verb(
        name = "isfile",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description = "Return whether the local path is a regular file, following symbolic links.")
    public static boolean isFile(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "path",
                description =
                    "Local path or file: URI; relative paths use the host working directory")
            String path) {
      return java.nio.file.Files.isRegularFile(CoreIoSupport.path(path));
    }

    @Verb(
        name = "isdirectory",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description = "Return whether the local path is a directory, following symbolic links.")
    public static boolean isDirectory(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "path",
                description =
                    "Local path or file: URI; relative paths use the host working directory")
            String path) {
      return java.nio.file.Files.isDirectory(CoreIoSupport.path(path));
    }

    @Verb(
        name = "size",
        executionType = Verb.Type.FUNCTION,
        returns = Long.class,
        description =
            "Return the local file size in bytes; inaccessible or missing paths raise an I/O error.")
    public static long size(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "path",
                description =
                    "Local path or file: URI; relative paths use the host working directory")
            String path) {
      return CoreIoSupport.io(() -> java.nio.file.Files.size(CoreIoSupport.path(path)));
    }

    @Verb(
        name = "read",
        executionType = Verb.Type.FUNCTION,
        returns = String.class,
        description =
            "Read the entire local file as UTF-8 text; missing or unreadable files raise an I/O error.")
    public static String read(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "path",
                description =
                    "Local path or file: URI; relative paths use the host working directory")
            String path) {
      return CoreIoSupport.io(
          () ->
              java.nio.file.Files.readString(
                  CoreIoSupport.path(path), java.nio.charset.StandardCharsets.UTF_8));
    }

    @Verb(
        name = "readbytes",
        executionType = Verb.Type.FUNCTION,
        returns = byte[].class,
        description =
            "Read the entire local file as a byte array; missing or unreadable files raise an I/O error.")
    public static byte[] readBytes(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "path",
                description =
                    "Local path or file: URI; relative paths use the host working directory")
            String path) {
      return CoreIoSupport.io(() -> java.nio.file.Files.readAllBytes(CoreIoSupport.path(path)));
    }

    @Verb(
        name = "write",
        executionType = Verb.Type.FUNCTION,
        returns = String.class,
        description =
            "Create or overwrite a local file with UTF-8 text and return its absolute path. Parent directories must already exist.")
    public static String write(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "path",
                description =
                    "Local path or file: URI; relative paths use the host working directory")
            String path,
        @Verb.Argument(
                name = "text",
                description = "Text to write or encode/decode as specified by the verb")
            String text) {
      return CoreIoSupport.write(CoreIoSupport.path(path), text, false);
    }

    @Verb(
        name = "writebytes",
        executionType = Verb.Type.FUNCTION,
        returns = String.class,
        description =
            "Create or overwrite a local file with bytes and return its absolute path. Parent directories must already exist.")
    public static String writeBytes(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "path",
                description =
                    "Local path or file: URI; relative paths use the host working directory")
            String path,
        @Verb.Argument(name = "bytes", description = "Bytes to write") byte[] bytes) {
      return CoreIoSupport.writeBytes(CoreIoSupport.path(path), bytes);
    }

    @Verb(
        name = "append",
        executionType = Verb.Type.FUNCTION,
        returns = String.class,
        description =
            "Append UTF-8 text to a local file, creating it if absent, and return its absolute path.")
    public static String append(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "path",
                description =
                    "Local path or file: URI; relative paths use the host working directory")
            String path,
        @Verb.Argument(
                name = "text",
                description = "Text to write or encode/decode as specified by the verb")
            String text) {
      return CoreIoSupport.write(CoreIoSupport.path(path), text, true);
    }

    @Verb(
        name = "mkdir",
        executionType = Verb.Type.FUNCTION,
        returns = String.class,
        description =
            "Create a local directory and any missing parent directories; return its absolute path.")
    public static String mkdir(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "path",
                description =
                    "Local path or file: URI; relative paths use the host working directory")
            String path) {
      return CoreIoSupport.io(
          () -> java.nio.file.Files.createDirectories(CoreIoSupport.path(path)).toString());
    }

    @Verb(
        name = "list",
        executionType = Verb.Type.FUNCTION,
        returns = List.class,
        description =
            "Return sorted absolute paths of the direct entries in a local directory; traversal is not recursive.")
    public static List<String> list(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "path",
                description =
                    "Local path or file: URI; relative paths use the host working directory")
            String path) {
      return CoreIoSupport.list(CoreIoSupport.path(path));
    }

    @Verb(
        name = "copy",
        executionType = Verb.Type.FUNCTION,
        returns = String.class,
        description =
            "Copy a local path without replacing an existing destination; return the destination absolute path. Directory contents are not copied recursively.")
    public static String copy(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "source", description = "Local source path") String source,
        @Verb.Argument(
                name = "destination",
                description = "Local destination path; parent directories must exist")
            String destination) {
      return CoreIoSupport.io(
          () ->
              java.nio.file.Files.copy(CoreIoSupport.path(source), CoreIoSupport.path(destination))
                  .toString());
    }

    @Verb(
        name = "move",
        executionType = Verb.Type.FUNCTION,
        returns = String.class,
        description =
            "Move a local path without replacing an existing destination; return the destination absolute path.")
    public static String move(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "source", description = "Local source path") String source,
        @Verb.Argument(
                name = "destination",
                description = "Local destination path; parent directories must exist")
            String destination) {
      return CoreIoSupport.io(
          () ->
              java.nio.file.Files.move(CoreIoSupport.path(source), CoreIoSupport.path(destination))
                  .toString());
    }

    @Verb(
        name = "delete",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description =
            "Delete a local file or empty directory; return `false` if absent. Nonempty directories raise an I/O error.")
    public static boolean delete(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "path",
                description =
                    "Local path or file: URI; relative paths use the host working directory")
            String path) {
      return CoreIoSupport.io(() -> java.nio.file.Files.deleteIfExists(CoreIoSupport.path(path)));
    }

    @Verb(
        name = "temp",
        executionType = Verb.Type.FUNCTION,
        returns = File.class,
        producesAgent = "core.file",
        description =
            "Create an empty `.tmp` file in the JVM temporary directory and return a `core.file` handle. The prefix needs at least three characters; callers own cleanup.")
    public static File temp(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "prefix",
                description = "Temporary filename prefix, at least three characters")
            String prefix) {
      if (prefix == null || prefix.length() < 3)
        throw new KlabIllegalArgumentException(
            "Temporary file prefix needs at least three characters");
      return CoreIoSupport.io(() -> new File(java.nio.file.Files.createTempFile(prefix, ".tmp")));
    }

    @Verb(
        name = "path",
        executionType = Verb.Type.FUNCTION,
        returns = String.class,
        description = "Return this handle's normalized absolute local path.")
    public String path(RuntimeAgent.Scope scope) {
      return CoreIoSupport.require(path).toString();
    }

    @Verb(
        name = "info",
        executionType = Verb.Type.FUNCTION,
        returns = Map.class,
        description =
            "Return metadata for the bound path: `path`, `name`, `exists`, `file`, `directory`, `readable`, `writable`, `size`, and `modified`.")
    public Map<String, Object> info(RuntimeAgent.Scope scope) {
      return CoreIoSupport.fileInfo(CoreIoSupport.require(path));
    }

    @Verb(
        name = "present",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description = "Return whether the bound local path exists, following symbolic links.")
    public boolean present(RuntimeAgent.Scope scope) {
      return exists(scope, path(scope));
    }

    @Verb(
        name = "text",
        executionType = Verb.Type.FUNCTION,
        returns = String.class,
        description =
            "Read the entire bound file as UTF-8 text; missing or unreadable files raise an I/O error.")
    public String text(RuntimeAgent.Scope scope) {
      return read(scope, path(scope));
    }

    @Verb(
        name = "bytes",
        executionType = Verb.Type.FUNCTION,
        returns = byte[].class,
        description =
            "Read the entire bound file as a byte array; missing or unreadable files raise an I/O error.")
    public byte[] bytes(RuntimeAgent.Scope scope) {
      return readBytes(scope, path(scope));
    }

    @Verb(
        name = "save",
        executionType = Verb.Type.FUNCTION,
        returns = String.class,
        description =
            "Create or overwrite the bound file with UTF-8 text and return its absolute path. Parent directories must already exist.")
    public String save(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "text",
                description = "Text to write or encode/decode as specified by the verb")
            String text) {
      return write(scope, path(scope), text);
    }

    @Verb(
        name = "savebytes",
        executionType = Verb.Type.FUNCTION,
        returns = String.class,
        description =
            "Create or overwrite the bound file with bytes and return its absolute path. Parent directories must already exist.")
    public String saveBytes(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "bytes", description = "Bytes to write") byte[] bytes) {
      return writeBytes(scope, path(scope), bytes);
    }

    @Verb(
        name = "appendtext",
        executionType = Verb.Type.FUNCTION,
        returns = String.class,
        description =
            "Append UTF-8 text to the bound file, creating it if absent, and return its absolute path.")
    public String appendText(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "text",
                description = "Text to write or encode/decode as specified by the verb")
            String text) {
      return append(scope, path(scope), text);
    }

    @Verb(
        name = "makedirectories",
        executionType = Verb.Type.FUNCTION,
        returns = String.class,
        description =
            "Create the bound directory and any missing parent directories; return its absolute path.")
    public String makeDirectories(RuntimeAgent.Scope scope) {
      return mkdir(scope, path(scope));
    }

    @Verb(
        name = "entries",
        executionType = Verb.Type.FUNCTION,
        returns = List.class,
        description =
            "Return sorted absolute paths of the bound directory's direct entries; traversal is not recursive.")
    public List<String> entries(RuntimeAgent.Scope scope) {
      return list(scope, path(scope));
    }

    @Verb(
        name = "copyto",
        executionType = Verb.Type.FUNCTION,
        returns = File.class,
        producesAgent = "core.file",
        description =
            "Copy the bound path without replacing the destination and return a new `core.file` handle. The source handle is unchanged; directory contents are not copied recursively.")
    public File copyTo(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "destination",
                description = "Local destination path; parent directories must exist")
            String destination) {
      return create(scope, copy(scope, path(scope), destination));
    }

    @Verb(
        name = "moveto",
        executionType = Verb.Type.FUNCTION,
        returns = File.class,
        producesAgent = "core.file",
        description =
            "Move the bound path without replacing the destination and return a new `core.file` handle. The original handle retains its old path.")
    public File moveTo(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "destination",
                description = "Local destination path; parent directories must exist")
            String destination) {
      return create(scope, move(scope, path(scope), destination));
    }

    @Verb(
        name = "remove",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description =
            "Delete the bound file or empty directory; return `false` if absent. Nonempty directories raise an I/O error.")
    public boolean remove(RuntimeAgent.Scope scope) {
      return delete(scope, path(scope));
    }

    @Verb(
        name = "child",
        executionType = Verb.Type.FUNCTION,
        returns = File.class,
        producesAgent = "core.file",
        description =
            "Resolve a relative path against the bound path and return a normalized `core.file` handle without creating a file. Parent traversal (`..`) is allowed.")
    public File child(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "relative",
                description = "Relative path or URL reference, resolved against the handle or base")
            String relative) {
      return new File(CoreIoSupport.child(path, relative));
    }

    @Verb(
        name = "parent",
        executionType = Verb.Type.FUNCTION,
        returns = File.class,
        producesAgent = "core.file",
        description =
            "Return a `core.file` handle for the parent path, or `null` for a filesystem root.")
    public File parent(RuntimeAgent.Scope scope) {
      var parent = CoreIoSupport.require(path).getParent();
      return parent == null ? null : new File(parent);
    }
  }

  /** URL inspection and bounded asynchronous access; see docs/AGENTS_REFERENCE.md. */
  @Actor(name = "url", description = "HTTP, HTTPS and file URL operations and bound URL handles")
  public static class Url {
    private final java.net.URI uri;

    /** Catalog instance; access verbs require a handle returned by new. */
    public Url() {
      this.uri = null;
    }

    private Url(java.net.URI uri) {
      this.uri = uri;
    }

    @Verb(
        name = "new",
        executionType = Verb.Type.FUNCTION,
        returns = Url.class,
        producesAgent = "core.url",
        description =
            "Create a `core.url` handle for a normalized absolute `http:`, `https:`, or `file:` URL without accessing it. Embedded user credentials are rejected.")
    public static Url create(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "address",
                description = "Absolute http:, https:, or file: URL without embedded credentials")
            String address) {
      return new Url(CoreIoSupport.uri(address));
    }

    @Verb(
        name = "inspect",
        executionType = Verb.Type.FUNCTION,
        returns = Map.class,
        description =
            "Return parsed URL components: `address`, `scheme`, `host`, `port`, `path`, `query`, and `fragment`. No network access occurs.")
    public static Map<String, Object> inspect(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "address",
                description = "Absolute http:, https:, or file: URL without embedded credentials")
            String address) {
      return CoreIoSupport.urlInfo(CoreIoSupport.uri(address));
    }

    @Verb(
        name = "resolve",
        executionType = Verb.Type.FUNCTION,
        returns = Url.class,
        producesAgent = "core.url",
        description =
            "Resolve a relative reference against an absolute URL and return a `core.url` handle without accessing it.")
    public static Url resolve(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "base", description = "Absolute base URL") String base,
        @Verb.Argument(
                name = "relative",
                description = "Relative path or URL reference, resolved against the handle or base")
            String relative) {
      return new Url(CoreIoSupport.resolve(CoreIoSupport.uri(base), relative));
    }

    @Verb(
        name = "encode",
        executionType = Verb.Type.FUNCTION,
        returns = String.class,
        description =
            "Encode text using UTF-8 form URL encoding: spaces become `+` and reserved characters are percent-encoded.")
    public static String encode(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "text",
                description = "Text to write or encode/decode as specified by the verb")
            String text) {
      return CoreIoSupport.encode(text);
    }

    @Verb(
        name = "decode",
        executionType = Verb.Type.FUNCTION,
        returns = String.class,
        description =
            "Decode UTF-8 form URL encoding, including `+` as a space; malformed escapes are errors.")
    public static String decode(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "text",
                description = "Text to write or encode/decode as specified by the verb")
            String text) {
      return CoreIoSupport.decode(text);
    }

    @Verb(
        name = "read",
        executionType = Verb.Type.SUPPLIER,
        returns = String.class,
        description =
            "Asynchronously GET the URL and supply its entire body as UTF-8 text. HTTP non-2xx responses fail; redirects are not followed. Defaults: 10-second connect/read timeouts and a 16 MiB response limit.")
    public static CompletableFuture<String> read(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "address",
                description = "Absolute http:, https:, or file: URL without embedded credentials")
            String address) {
      var uri = CoreIoSupport.uri(address);
      return CoreIoSupport.async(
          () -> new String(CoreIoSupport.get(uri), java.nio.charset.StandardCharsets.UTF_8));
    }

    @Verb(
        name = "readbytes",
        executionType = Verb.Type.SUPPLIER,
        returns = byte[].class,
        description =
            "Asynchronously GET the URL and supply its entire body as bytes. HTTP non-2xx responses fail; redirects are not followed. Defaults: 10-second connect/read timeouts and a 16 MiB response limit.")
    public static CompletableFuture<byte[]> readBytes(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "address",
                description = "Absolute http:, https:, or file: URL without embedded credentials")
            String address) {
      var uri = CoreIoSupport.uri(address);
      return CoreIoSupport.async(() -> CoreIoSupport.get(uri));
    }

    @Verb(
        name = "request",
        executionType = Verb.Type.SUPPLIER,
        returns = Map.class,
        description =
            "Asynchronously request the URL using `GET`, `HEAD`, `POST`, `PUT`, `DELETE`, or `OPTIONS` and an optional UTF-8 body. Metadata: `:headers` string map, `:timeout` positive milliseconds (default 10000), `:maxbytes` positive byte limit (default 16777216). Supply a map with `status`, `headers`, UTF-8 `body`, `bytes`, and `address`, including non-2xx responses. Redirects are not followed; GET/HEAD reject a body, and file URLs support only GET without headers.")
    public static CompletableFuture<Map<String, Object>> request(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "address",
                description = "Absolute http:, https:, or file: URL without embedded credentials")
            String address,
        @Verb.Argument(
                name = "method",
                description =
                    "Case-sensitive HTTP method: GET, HEAD, POST, PUT, DELETE, or OPTIONS")
            String method,
        @Verb.Argument(
                name = "body",
                description = "Optional UTF-8 request body; not permitted for GET or HEAD",
                optional = true)
            String body,
        Metadata options) {
      var uri = CoreIoSupport.uri(address);
      var snapshot = CoreIoSupport.options(options);
      return CoreIoSupport.async(() -> CoreIoSupport.request(uri, method, body, snapshot).asMap());
    }

    @Verb(
        name = "download",
        executionType = Verb.Type.SUPPLIER,
        returns = File.class,
        producesAgent = "core.file",
        description =
            "Asynchronously GET the URL, then create or replace the destination with response bytes and supply a `core.file` handle. HTTP non-2xx responses fail before writing; parents must exist. Defaults: 10-second connect/read timeouts and a 16 MiB response limit; redirects are not followed.")
    public static CompletableFuture<File> download(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "address",
                description = "Absolute http:, https:, or file: URL without embedded credentials")
            String address,
        @Verb.Argument(
                name = "destination",
                description = "Local destination path; parent directories must exist")
            String destination) {
      var uri = CoreIoSupport.uri(address);
      var path = CoreIoSupport.path(destination);
      return CoreIoSupport.async(() -> CoreIoSupport.download(uri, path));
    }

    @Verb(
        name = "address",
        executionType = Verb.Type.FUNCTION,
        returns = String.class,
        description = "Return this handle's normalized absolute URL string.")
    public String address(RuntimeAgent.Scope scope) {
      return CoreIoSupport.require(uri).toString();
    }

    @Verb(
        name = "info",
        executionType = Verb.Type.FUNCTION,
        returns = Map.class,
        description =
            "Return parsed components of the bound URL: `address`, `scheme`, `host`, `port`, `path`, `query`, and `fragment`. No network access occurs.")
    public Map<String, Object> info(RuntimeAgent.Scope scope) {
      return CoreIoSupport.urlInfo(CoreIoSupport.require(uri));
    }

    @Verb(
        name = "child",
        executionType = Verb.Type.FUNCTION,
        returns = Url.class,
        producesAgent = "core.url",
        description =
            "Resolve a relative reference against the bound URL and return a new `core.url` handle without accessing it.")
    public Url child(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "relative",
                description = "Relative path or URL reference, resolved against the handle or base")
            String relative) {
      return new Url(CoreIoSupport.resolve(CoreIoSupport.require(uri), relative));
    }

    @Verb(
        name = "text",
        executionType = Verb.Type.SUPPLIER,
        returns = String.class,
        description =
            "Asynchronously GET the bound URL and supply UTF-8 text. HTTP non-2xx responses fail; redirects are not followed. Defaults: 10-second connect/read timeouts and a 16 MiB response limit.")
    public CompletableFuture<String> text(RuntimeAgent.Scope scope) {
      return read(scope, address(scope));
    }

    @Verb(
        name = "bytes",
        executionType = Verb.Type.SUPPLIER,
        returns = byte[].class,
        description =
            "Asynchronously GET the bound URL and supply response bytes. HTTP non-2xx responses fail; redirects are not followed. Defaults: 10-second connect/read timeouts and a 16 MiB response limit.")
    public CompletableFuture<byte[]> bytes(RuntimeAgent.Scope scope) {
      return readBytes(scope, address(scope));
    }

    @Verb(
        name = "fetch",
        executionType = Verb.Type.SUPPLIER,
        returns = Map.class,
        description =
            "Asynchronously request the bound URL using `GET`, `HEAD`, `POST`, `PUT`, `DELETE`, or `OPTIONS` and an optional UTF-8 body. Metadata: `:headers` string map, `:timeout` positive milliseconds (default 10000), `:maxbytes` positive byte limit (default 16777216). Supply `status`, `headers`, UTF-8 `body`, `bytes`, and `address`, including non-2xx responses. Redirects are not followed; GET/HEAD reject a body, and file URLs support only GET without headers.")
    public CompletableFuture<Map<String, Object>> fetch(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "method",
                description =
                    "Case-sensitive HTTP method: GET, HEAD, POST, PUT, DELETE, or OPTIONS")
            String method,
        @Verb.Argument(
                name = "body",
                description = "Optional UTF-8 request body; not permitted for GET or HEAD",
                optional = true)
            String body,
        Metadata options) {
      return request(scope, address(scope), method, body, options);
    }

    @Verb(
        name = "downloadto",
        executionType = Verb.Type.SUPPLIER,
        returns = File.class,
        producesAgent = "core.file",
        description =
            "Asynchronously GET the bound URL, then create or replace the destination and supply a `core.file` handle. HTTP non-2xx responses fail before writing; parents must exist. Defaults: 10-second connect/read timeouts and a 16 MiB response limit; redirects are not followed.")
    public CompletableFuture<File> downloadTo(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "destination",
                description = "Local destination path; parent directories must exist")
            String destination) {
      return download(scope, address(scope), destination);
    }
  }

  /**
   * Service-owned outgoing email; configuration remains exclusively in the service settings API.
   */
  @Actor(
      name = "email",
      description = "Send email using the calling agent's host service configuration")
  public static class Email {

    @Verb(
        name = "configured",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description = "Check whether outgoing email is enabled and configured; never contacts SMTP")
    public static boolean configured(RuntimeAgent.Scope scope) {
      var manager = manager(scope);
      return manager != null && manager.isConfigured();
    }

    @Verb(
        name = "status",
        executionType = Verb.Type.FUNCTION,
        returns = Map.class,
        description =
            "Return available, enabled, configured and missing setting names without credentials")
    public static Map<String, Object> status(RuntimeAgent.Scope scope) {
      var manager = manager(scope);
      if (manager == null) {
        return Map.of(
            "available", false, "enabled", false, "configured", false, "missing", List.of());
      }
      var status = manager.getConfigurationStatus();
      return Map.of(
          "available",
          true,
          "enabled",
          status.enabled(),
          "configured",
          status.configured(),
          "missing",
          status.missingOrInvalidSettings().stream().map(Enum::name).toList());
    }

    @Verb(
        name = "send",
        executionType = Verb.Type.SUPPLIER,
        returns = Boolean.class,
        description =
            "Send UTF-8 plain text; supply false if unavailable or unconfigured, true on SMTP acceptance")
    public static CompletableFuture<Boolean> send(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "to", description = "Recipient email address") String recipient,
        @Verb.Argument(name = "subject", description = "Single-line subject") String subject,
        @Verb.Argument(name = "body", description = "Plain text message body") String body) {
      return send(scope, recipient, subject, body, false);
    }

    @Verb(
        name = "sendhtml",
        executionType = Verb.Type.SUPPLIER,
        returns = Boolean.class,
        description =
            "Send UTF-8 HTML; supply false if unavailable or unconfigured, true on SMTP acceptance")
    public static CompletableFuture<Boolean> sendHtml(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "to", description = "Recipient email address") String recipient,
        @Verb.Argument(name = "subject", description = "Single-line subject") String subject,
        @Verb.Argument(name = "body", description = "HTML message body") String body) {
      return send(scope, recipient, subject, body, true);
    }

    private static CompletableFuture<Boolean> send(
        RuntimeAgent.Scope scope, String recipient, String subject, String body, boolean html) {
      var manager = manager(scope);
      if (manager == null) return CompletableFuture.completedFuture(false);
      // Blocking SMTP work runs on a virtual thread, outside the calling action thread.
      return CompletableFuture.supplyAsync(
          () -> manager.send(recipient, subject, body, html),
          task -> Thread.startVirtualThread(task));
    }

    private static EmailManager manager(RuntimeAgent.Scope scope) {
      // Session and context scopes inherit ServiceUserScope and retain their exact host service.
      // Never borrow SMTP configuration or credentials from a connected peer service/client.
      if (scope != null
          && scope.getScope() instanceof ServiceUserScope serviceScope
          && serviceScope.getService() instanceof BaseService service) {
        return service.getEmailManager();
      }
      return null;
    }
  }

  /**
   * ContextScope proxy; query contracts and proposed event emitters are in docs/DIGITALTWINS.md.
   */
  @Actor(name = "context", description = "Digital twin actor")
  public static class Context {

    private final ContextScope context;

    public Context() {
      this.context = null;
    }

    public Context(ContextScope context) {
      this.context = Objects.requireNonNull(context, "context");
    }

    private ContextScope requireContext() {
      if (context == null)
        throw new KlabIllegalStateException(
            "Use context.new, context.current or context.wrap first");
      return context;
    }

    private org.integratedmodelling.klab.runtime.kactors.TwinCommunication communication(RuntimeAgent.Scope scope) {
      if (!(scope.getAgent() instanceof RuntimeAgentBase runtime))
        throw new IllegalStateException("Context communication requires a bound actor");
      return runtime.twinCommunication();
    }

    @Verb(name = "agents", executionType = Verb.Type.FUNCTION, returns = Map.class,
        description = "Find currently contactable peers inside the calling binding's perception")
    public Map<String,Object> agents(RuntimeAgent.Scope scope, Metadata options) {
      return communication(scope).agents(requireContext(), options);
    }

    @Verb(name = "agent", executionType = Verb.Type.FUNCTION, producesAgent = "core.agent",
        description = "Resolve an observation, CONTEXT, or stable peer reference for messaging")
    public Agent agent(RuntimeAgent.Scope scope, @Verb.Argument(name = "ref", description = "Stable peer reference") Object ref) {
      var peer = communication(scope).agent(requireContext(), ref);
      return peer == null ? null : new Agent(peer);
    }

    @Verb(name = "grantcontact", executionType = Verb.Type.FUNCTION, returns = Void.class,
        description = "Set the direct message classes this binding accepts from a verified principal")
    public void grantcontact(RuntimeAgent.Scope scope, @Verb.Argument(name = "principal", description = "Issuer-qualified k.LAB principal ID") String principal,
        @Verb.Argument(name = "classes", description = "Allowed direct message constants, or an empty list to revoke") Object classes) {
      communication(scope).grantContact(principal, classes);
    }

    @Verb(name = "monitor", executionType = Verb.Type.FUNCTION, returns = Void.class,
        description = "Grant or revoke twin-wide monitoring for a declared handler from the owner's context behavior")
    public void monitor(RuntimeAgent.Scope scope, @Verb.Argument(name = "ref", description = "Stable binding reference") Object ref,
        @Verb.Argument(name = "type", description = "Declared event selector") Object type, Metadata options) {
      communication(scope).monitor(ref, type, options);
    }

    @Verb(name = "subscribe", executionType = Verb.Type.FUNCTION, returns = Void.class,
        description = "Enable or narrow a declared context event subscription")
    public void subscribe(RuntimeAgent.Scope scope, @Verb.Argument(name = "type", description = "Declared event selector") Object type, Metadata options) {
      communication(scope).subscribe(type, options, true);
    }

    @Verb(name = "unsubscribe", executionType = Verb.Type.FUNCTION, returns = Void.class,
        description = "Disable a declared context event subscription")
    public void unsubscribe(RuntimeAgent.Scope scope, @Verb.Argument(name = "type", description = "Declared event selector") Object type, Metadata options) {
      communication(scope).subscribe(type, options, false);
    }

    @Verb(
        name = "wrap",
        executionType = Verb.Type.FUNCTION,
        producesAgent = "core.context",
        description =
            "Borrow an existing ContextScope without creating a twin or taking cleanup ownership")
    public static Context wrap(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "context", description = "Existing ContextScope")
            ContextScope context) {
      return new Context(context);
    }

    @Verb(
        name = "current",
        executionType = Verb.Type.FUNCTION,
        producesAgent = "core.context",
        description =
            "Borrow the calling agent's current context; fails if the agent has no context")
    public static Context current(RuntimeAgent.Scope scope) {
      if (scope == null || scope.getContext() == null)
        throw new KlabIllegalStateException("The calling agent has no context");
      return new Context(scope.getContext());
    }

    @Verb(
        name = "focus",
        executionType = Verb.Type.FUNCTION,
        producesAgent = "core.context",
        description =
            "Return a proxy focused by :within observation or :source observation :target observation")
    public Context focus(RuntimeAgent.Scope scope, Metadata options) {
      for (String key : options.keySet())
        if (!Set.of("within", "source", "target").contains(key))
          throw new IllegalArgumentException("Unknown focus option: " + key);
      return new Context(ContextActorSupport.focus(requireContext(), options));
    }

    @Verb(
        name = "scope",
        executionType = Verb.Type.FUNCTION,
        returns = ContextScope.class,
        description = "Return the underlying `ContextScope` of this context handle.")
    public ContextScope scope(RuntimeAgent.Scope scope) {
      return requireContext();
    }

    @Verb(
        name = "twin",
        executionType = Verb.Type.FUNCTION,
        returns = DigitalTwin.class,
        description =
            "Return the underlying `DigitalTwin`; fail if no twin is available in this context.")
    public DigitalTwin twin(RuntimeAgent.Scope scope) {
      var twin = requireContext().getDigitalTwin();
      if (twin == null)
        throw new KlabIllegalStateException("No digital twin is available in this context");
      return twin;
    }

    @Verb(
        name = "graph",
        executionType = Verb.Type.FUNCTION,
        returns = org.integratedmodelling.klab.api.data.KnowledgeGraph.class,
        description = "Return the digital twin's knowledge graph.")
    public org.integratedmodelling.klab.api.data.KnowledgeGraph graph(RuntimeAgent.Scope scope) {
      return twin(scope).getKnowledgeGraph();
    }

    @Verb(
        name = "scheduler",
        executionType = Verb.Type.FUNCTION,
        returns = org.integratedmodelling.klab.api.digitaltwin.Scheduler.class,
        description = "Return the digital twin's scheduler without advancing time.")
    public org.integratedmodelling.klab.api.digitaltwin.Scheduler scheduler(
        RuntimeAgent.Scope scope) {
      return twin(scope).getScheduler();
    }

    @Verb(
        name = "timeline",
        executionType = Verb.Type.FUNCTION,
        returns = Map.class,
        description = "Read scheduler epochStart, epochEnd and resolution without advancing time")
    public Map<String, Object> timeline(RuntimeAgent.Scope scope) {
      var scheduler = Objects.requireNonNull(scheduler(scope), "No scheduler available");
      var snapshot = new LinkedHashMap<String, Object>();
      snapshot.put("epochStart", scheduler.epochStart());
      snapshot.put("epochEnd", scheduler.epochEnd());
      snapshot.put("resolution", scheduler.resolution());
      return Collections.unmodifiableMap(snapshot);
    }

    @Verb(
        name = "close",
        executionType = Verb.Type.FUNCTION,
        returns = Void.class,
        description =
            "Explicitly close the underlying context according to its persistence policy; affects all proxies")
    public void close(RuntimeAgent.Scope scope) {
      requireContext().close();
    }

    @Verb(
        name = "storagemanager",
        executionType = Verb.Type.FUNCTION,
        returns = org.integratedmodelling.klab.api.digitaltwin.StorageManager.class,
        description = "Return the digital twin's storage manager.")
    public org.integratedmodelling.klab.api.digitaltwin.StorageManager storageManager(
        RuntimeAgent.Scope scope) {
      return twin(scope).getStorageManager();
    }

    @Verb(
        name = "storage",
        executionType = Verb.Type.FUNCTION,
        returns = org.integratedmodelling.klab.api.data.Storage.class,
        description =
            "Retrieve existing observation storage; absent or inaccessible storage raises a backend error")
    public org.integratedmodelling.klab.api.data.Storage storage(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "observation", description = "Observation in this twin")
            Observation observation) {
      return storageManager(scope).getStorage(Objects.requireNonNull(observation, "observation"));
    }

    @Verb(
        name = "members",
        executionType = Verb.Type.FUNCTION,
        returns = List.class,
        description =
            "Return an iterable snapshot of a cohort's direct HAS_MEMBER observations; accepts limit and offset")
    public List<?> members(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "cohort", description = "Cohort in this twin")
            org.integratedmodelling.klab.api.knowledge.Cohort cohort,
        Metadata options) {
      for (String key : options.keySet())
        if (!Set.of("limit", "offset").contains(key))
          throw new IllegalArgumentException("Unknown members option: " + key);
      var queryOptions = Metadata.create();
      queryOptions.putAll(options);
      queryOptions.put("source", Objects.requireNonNull(cohort, "cohort"));
      queryOptions.put(
          "along", org.integratedmodelling.klab.api.digitaltwin.GraphModel.Relationship.HAS_MEMBER);
      queryOptions.put("all", true);
      return (List<?>) ContextActorSupport.query(requireContext(), queryOptions);
    }

    /**
     * Create a session-owned context. Context composition remains a documented proposal.
     *
     * @param agentScope
     * @return
     */
    @Verb(
        name = "new",
        executionType = Verb.Type.FUNCTION,
        producesAgent = "core.context",
        description = "Create a new context")
    public static Context createContext(AgentScope agentScope, Object... args) {

      var options = ContextActorSupport.metadata(args);
      for (String key : options.keySet())
        if (!Set.of("name", "description", "persistence", "behavior").contains(key))
          throw new IllegalArgumentException("Unknown context creation option: " + key);
      if (args != null)
        for (Object argument : args)
          if (!(argument instanceof String
              || argument instanceof Persistence
              || argument instanceof Metadata))
            throw new IllegalArgumentException(
                "Context.new accepts a name, Persistence and creation metadata; use wrap for an existing scope");
      for (String key : List.of("name", "description", "behavior"))
        if (options.containsKey(key) && !(options.get(key) instanceof String))
          throw new IllegalArgumentException(key + " must be a string");
      var persistence =
          options.containsKey("persistence")
              ? (Persistence)
                  org.integratedmodelling.klab.runtime.kactors.JavaArgumentConversions.enumValue(
                      options.get("persistence"), Persistence.class)
              : Utils.Collections.findElement(args, Persistence.ONE_OFF);

      var aScope = agentScope.getAgent().getCreationScope();
      if (aScope instanceof SessionScope sessionScope) {

        var builder =
            DigitalTwin.Configuration.builder()
                .name(
                    options.containsKey("name")
                        ? (String) options.get("name")
                        : Utils.Collections.findElement(args, "Unnamed context"))
                .persistence(persistence)
                .behaviorUrn((String) options.get("behavior"))
                .serviceId(aScope.getService(RuntimeService.class).serviceId())
                .serverUrl(aScope.getService(RuntimeService.class).getUrl())
                .owner(sessionScope.getUser().getUsername())
                .description(
                    options.containsKey("description")
                        ? (String) options.get("description")
                        : "Created by agent "
                            + agentScope.getAgent().getName()
                            + " on "
                            + TimeInstant.create())
                .accessRights(ResourcePrivileges.create(sessionScope));

        var context = sessionScope.createContext(builder.build());

        // register for disposal if we're running a test
        if (agentScope instanceof TestCaseBase.TestCaseScope testScope) {
          testScope.registerContext(context);
        }

        return new Context(context);
      }

      throw new KlabIllegalStateException("Context creation is only supported in a session scope");
    }

    @Verb(
        name = "query",
        executionType = Verb.Type.FUNCTION,
        description =
            "Select typed RuntimeAssets by ID, URN or exact observation semantics. "
                + "Use :within for focused children, :source/:target for directed traversal, "
                + "both endpoints for LINK results, :along for the edge type, and +all for a list. "
                + "Supports :limit, :offset and :depth. See docs/DIGITALTWINS.md.")
    public Object query(AgentScope scope, Object... arguments) {
      return ContextActorSupport.query(requireContext(), arguments);
    }

    @Verb(
        name = "submit",
        executionType = Verb.Type.SUPPLIER,
        returns = Observation.class,
        description =
            """
            Submit an observation to the digital twin. Use :observer observation to select a persisted
            Agent, or !observer to inhibit automatic default observer creation in root submissions.
            Use !consequences to disable consequence assessment for the submitted resolution cycle.""")
    public CompletableFuture<Observation> submit(AgentScope scope, Object... arguments) {

      if (scope.isDone())
        return CompletableFuture.failedFuture(
            new java.util.concurrent.CancellationException("Agent submission cancelled"));
      var metadata = ContextActorSupport.metadata(arguments);
      var selectedContext = ContextActorSupport.submissionScope(requireContext(), metadata);
      return submitObservation(scope, selectedContext, arguments);
    }

    @Verb(
        name = "table",
        executionType = Verb.Type.SUPPLIER,
        producesAgent = "core.table",
        description = "Submit a named table, optionally +print its Markdown, and return the computed snapshot")
    public CompletableFuture<Table> table(
        AgentScope scope, @Verb.Argument(name = "urn", description = "Qualified define table URN") String urn,
        Metadata options) {
      if (scope.isDone()) return CompletableFuture.failedFuture(
          new java.util.concurrent.CancellationException("Table submission cancelled"));
      var submissionOptions = ContextActorSupport.metadata(options);
      var printOption = submissionOptions.getOrDefault("print", false);
      if (!(printOption instanceof Boolean print))
        throw new IllegalArgumentException("The table print option requires a Boolean");
      submissionOptions.remove("print");
      var selected = ContextActorSupport.submissionScope(requireContext(), submissionOptions);
      if (selected.getCurrentTransaction() != null)
        throw new IllegalStateException("Table snapshots require a committed context");
      var model = TableObservation.model(urn, selected);
      var agent = selected.getDigitalTwin().getKnowledgeGraph().requireAgent(scope.getAgent().getName());
      var submissionScope = selected.withResolutionConstraints(
          ResolutionConstraint.of(ResolutionConstraint.Type.Provenance, agent), TableObservation.constraint(model));
      var runtime = selected.getService(RuntimeService.class);
      var submission = runtime.submit(TableObservation.builder(model, submissionScope).make(), submissionScope);
      var result = new CompletableFuture<Table>();
      scope.disposeWith(() -> result.cancel(false));
      result.whenComplete((table, failure) -> { if (result.isCancelled()) submission.cancel(true); });
      submission.thenCompose(observation -> {
        if (scope.isDone() || result.isCancelled())
          throw new java.util.concurrent.CancellationException("Table submission cancelled");
        if (observation == null || observation.isEmpty() || observation.getId() <= 0
            || !(observation.getResolvedCoverage() > 0) || !TableObservation.isTable(observation.getObservable()))
          throw new IllegalArgumentException("Table model was not contextualized: " + urn
              + (observation == null ? "" : " " + observation.getNotifications()));
        var read = runtime.readTable(observation.getId(), submissionScope);
        result.whenComplete((table, failure) -> { if (result.isCancelled()) read.cancel(true); });
        return read;
      }).thenApply(report -> {
        var handle = new Table(report);
        if (print && !scope.isDone() && !result.isCancelled()) handle.print(scope);
        return handle;
      }).whenComplete((table, failure) -> {
        if (failure != null) result.completeExceptionally(failure);
        else if (result.complete(table)) selected.info("Computed table " + urn + " from "
            + table.result().inputs().size() + " model inputs at actuator " + table.result().planId());
      });
      return result;
    }

    private CompletableFuture<Observation> submitObservation(
        AgentScope scope, ContextScope selectedContext, Object... arguments) {
      var runtimeService = selectedContext.getService(RuntimeService.class);

      var provenanceAgent =
          selectedContext
              .getDigitalTwin()
              .getKnowledgeGraph()
              .requireAgent(scope.getAgent().getName());

      var builder = Observation.builder(selectedContext);
      // Options are never definition data, including multiple Metadata arguments merged above.
      Map<?, ?> definition = null;
      if (arguments != null)
        for (var argument : arguments)
          if (argument instanceof Map<?, ?> map && !(argument instanceof Metadata)) {
            definition = map;
            break;
          }
      var observable = Utils.Collections.findElement(arguments, KimObservable.class);
      var concept = Utils.Collections.findElement(arguments, KimConcept.class);
      var urn = Utils.Collections.findElement(arguments, Urn.class);
      var geometry = Utils.Collections.findElement(arguments, Geometry.class);

      String semanticDef =
          concept == null ? (observable == null ? null : observable.getUrn()) : concept.getUrn();
      Observable semantics = Utils.Collections.findElement(arguments, Observable.class);
      if (semanticDef != null) {
        semantics = selectedContext.getService(Reasoner.class).resolveObservable(semanticDef);
      }

      // definition MUST remain last
      var target =
          builder
              .observable(semantics)
              .identity(urn)
              .geometry(geometry)
              .definition(definition)
              .build();

      var submissionScope =
          selectedContext.withResolutionConstraints(
              ResolutionConstraint.of(ResolutionConstraint.Type.Provenance, provenanceAgent));

      var submission = runtimeService.submit(target, submissionScope);
      var result = submission.thenApply(observation -> {
        scope.rememberSubmission(observation, selectedContext);
        return observation;
      });
      result.whenComplete((observation, error) -> {
        if (result.isCancelled()) submission.cancel(true);
      });
      scope.disposeWith(() -> result.cancel(true));
      return result;
    }
  }

  @Actor(name = "table", description = "Immutable observation table returned by a context")
  public static class Table {
    private final ObservationTableResult result;

    public Table(ObservationTableResult result) {
      this.result = Objects.requireNonNull(result);
    }

    @Verb(name = "result", returns = ObservationTableResult.class, description = "Return the typed table structure")
    public ObservationTableResult result() {
      return result;
    }

    @Verb(name = "markdown", returns = String.class, description = "Render this snapshot as Markdown")
    public String markdown() {
      return ObservationTableText.markdown(result);
    }

    @Verb(name = "print", returns = Void.class, description = "Print the table as Markdown to the actor console")
    public void print(RuntimeAgent.Scope scope) {
      Console.println(scope, markdown());
    }

    @Verb(name = "csv", returns = String.class, description = "Export scalar cells and their parent coordinates as CSV text")
    public String csv() {
      return ObservationTableText.csv(result);
    }
  }

  /** Assertions and explicitly gated native testcase operations; see docs/TESTING.md. */
  @Actor(
      name = "inspector",
      description = "Asset assertions and bounded native testcase operations")
  public static class Inspector {

    @Verb(
        name = "viable",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description =
            "Check all assets. +data requires some data, +nodata all no-data, !nodata complete data. "
                + "!resolved requires substantial resolution; :mincoverage sets a coverage threshold.")
    public static boolean checkViable(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "assets",
                description = "Assets to inspect and inline policy metadata")
            Object... arguments) {
      var problems = problems(scope, arguments);
      if (!problems.isEmpty() && scope != null) Console.println(scope, String.join("; ", problems));
      return problems.isEmpty();
    }

    @Verb(
        name = "problems",
        executionType = Verb.Type.FUNCTION,
        returns = List.class,
        description = "Return viability failure reasons without recording assertions or printing.")
    public static List<String> problems(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "assets",
                description = "Assets to inspect and inline policy metadata")
            Object... arguments) {
      Object[] normalized =
          arguments == null
              ? null
              : Arrays.stream(arguments)
                  .map(a -> a instanceof Context context ? context.context : a)
                  .toArray();
      return InspectorSupport.problems(normalized);
    }

    @Verb(
        name = "present",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description = "Test whether a captured value is non-null, without interpreting viability.")
    public static boolean present(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "asset", description = "Captured value", optional = true)
            Object asset) {
      return asset != null;
    }

    @Verb(
        name = "resolved",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description = "Require positive resolution coverage, optionally at least minimum (0..1).")
    public static boolean resolved(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "observation", description = "Observation to inspect")
            Observation observation,
        @Verb.Argument(
                name = "minimum",
                description = "Minimum coverage; default zero means any positive coverage",
                optional = true)
            Number minimum) {
      return InspectorSupport.resolved(observation, minimum == null ? 0 : minimum.doubleValue());
    }

    @Verb(
        name = "hasdata",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description = "Require at least one valid value in scalar data or histogram snapshots.")
    public static boolean hasData(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "asset", description = "Observation, storage, shard or histogram")
            Object asset) {
      return InspectorSupport.hasData(asset, false);
    }

    @Verb(
        name = "nodata",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description = "Require nonempty evidence consisting entirely of no-data.")
    public static boolean noData(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "asset", description = "Observation, storage, shard or histogram")
            Object asset) {
      return InspectorSupport.allNoData(asset);
    }

    @Verb(
        name = "complete",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description = "Require valid data and zero missing values in every captured slice.")
    public static boolean complete(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "asset", description = "Observation, storage, shard or histogram")
            Object asset) {
      return InspectorSupport.hasData(asset, true);
    }

    @Verb(
        name = "inrange",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description =
            "Check inclusive numeric bounds across all captured histogram slices or a scalar value. Missing values are ignored; combine with complete.")
    public static boolean inRange(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "asset", description = "Observation, storage, shard or histogram")
            Object asset,
        @Verb.Argument(name = "minimum", description = "Inclusive finite lower bound")
            double minimum,
        @Verb.Argument(name = "maximum", description = "Inclusive finite upper bound")
            double maximum) {
      return InspectorSupport.inRange(asset, minimum, maximum);
    }

    @Verb(
        name = "metadata",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description =
            "Check that an observation metadata key exists and equals the expected value.")
    public static boolean metadata(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "observation", description = "Observation") Observation observation,
        @Verb.Argument(name = "key", description = "Metadata key") String key,
        @Verb.Argument(name = "expected", description = "Expected value", optional = true)
            Object expected) {
      return observation != null
          && observation.getMetadata() != null
          && observation.getMetadata().containsKey(key)
          && Objects.deepEquals(observation.getMetadata().get(key), expected);
    }

    @Verb(
        name = "graph",
        executionType = Verb.Type.FUNCTION,
        returns = org.integratedmodelling.klab.api.data.KnowledgeGraph.class,
        description =
            "Get the knowledge graph from a context actor, context scope, digital twin or graph.")
    public static org.integratedmodelling.klab.api.data.KnowledgeGraph graph(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "context", description = "Context actor, scope, twin or graph")
            Object context) {
      if (context instanceof Context actor) context = actor.context;
      if (context instanceof ContextScope contextScope) context = contextScope.getDigitalTwin();
      if (context instanceof DigitalTwin twin) context = twin.getKnowledgeGraph();
      if (context instanceof org.integratedmodelling.klab.api.data.KnowledgeGraph graph)
        return graph;
      throw new IllegalArgumentException("Expected a context, digital twin or knowledge graph");
    }

    @Verb(
        name = "contains",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description =
            "Check committed knowledge-graph membership by asset ID, numeric ID, or canonical URN.")
    public static boolean contains(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "context", description = "Context actor or context scope")
            Object context,
        @Verb.Argument(
                name = "asset",
                description = "Runtime asset, Long/Integer ID, String or URN")
            Object asset) {
      ContextScope ctx = contextScope(context);
      var graph = graph(scope, ctx);
      if (asset instanceof RuntimeAsset runtimeAsset) asset = runtimeAsset.getId();
      if (asset instanceof Long || asset instanceof Integer) {
        long id = ((Number) asset).longValue();
        return id > 0 && graph.getAsset(id, ctx, RuntimeAsset.class) != null;
      }
      if (asset instanceof Urn urn) asset = urn.toString();
      if (asset instanceof String urn) return graph.getAsset(urn, ctx, RuntimeAsset.class) != null;
      if (asset == null) return false;
      throw new IllegalArgumentException("Expected an asset, integer ID or canonical URN");
    }

    @Verb(
        name = "linked",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description =
            "Check a directed knowledge-graph relationship, including transaction-local links.")
    public static boolean linked(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "context", description = "Context actor or context scope")
            Object context,
        @Verb.Argument(name = "source", description = "Source asset") RuntimeAsset source,
        @Verb.Argument(name = "target", description = "Target asset") RuntimeAsset target,
        @Verb.Argument(name = "relationship", description = "Graph relationship")
            org.integratedmodelling.klab.api.digitaltwin.GraphModel.Relationship relationship) {
      if (source == null || target == null) return false;
      Objects.requireNonNull(relationship, "relationship");
      var ctx = contextScope(context);
      return graph(scope, ctx)
          .getLinks(
              source,
              org.integratedmodelling.klab.api.digitaltwin.GraphModel.Relationship.Direction
                  .OUTGOING,
              ctx,
              relationship)
          .stream()
          .anyMatch(link -> link.type() == relationship && sameAsset(link.target(), target));
    }

    @Verb(
        name = "acyclic",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description = "Check a captured directed JGraphT graph for cycles. Empty graphs pass.")
    public static boolean acyclic(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "graph", description = "Captured directed graph")
            org.jgrapht.Graph<?, ?> graph) {
      if (graph == null) return false;
      if (!graph.getType().isDirected())
        throw new IllegalArgumentException("Expected a directed graph");
      return !new org.jgrapht.alg.cycle.CycleDetector<>(graph).detectCycles();
    }

    private static ContextScope contextScope(Object context) {
      if (context instanceof Context actor) context = actor.context;
      if (context instanceof ContextScope ctx) return ctx;
      throw new IllegalArgumentException("Expected a context actor or context scope");
    }

    @Verb(
        name = "storage",
        executionType = Verb.Type.FUNCTION,
        returns = org.integratedmodelling.klab.api.data.Storage.class,
        description =
            "Retrieve existing observation storage from the supplied context; backend errors, including absent storage, propagate.")
    public static org.integratedmodelling.klab.api.data.Storage storage(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "context", description = "Context actor or context scope")
            Object context,
        @Verb.Argument(name = "observation", description = "Observation owned by this context")
            Observation observation) {
      if (observation == null) return null;
      return contextScope(context).getDigitalTwin().getStorageManager().getStorage(observation);
    }

    @Verb(
        name = "vertices",
        executionType = Verb.Type.FUNCTION,
        returns = Integer.class,
        description = "Count vertices of a captured JGraphT graph.")
    public static int vertices(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "graph", description = "Captured graph")
            org.jgrapht.Graph<?, ?> graph) {
      return Objects.requireNonNull(graph, "graph").vertexSet().size();
    }

    @Verb(
        name = "edges",
        executionType = Verb.Type.FUNCTION,
        returns = Integer.class,
        description = "Count edges of a captured JGraphT graph.")
    public static int edges(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "graph", description = "Captured graph")
            org.jgrapht.Graph<?, ?> graph) {
      return Objects.requireNonNull(graph, "graph").edgeSet().size();
    }

    @Verb(
        name = "scancheck",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description =
            "Compare bounded samples in partitioned, export and indexed text views; backend failures propagate.")
    public static boolean scancheck(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "context", description = "Context actor or context scope")
            Object context,
        @Verb.Argument(
                name = "observation",
                description = "Committed quality or detached quality query")
            Observation observation,
        @Verb.Argument(name = "curve", description = "Supported fill curve constant")
            org.integratedmodelling.klab.api.data.Data.FillCurve curve,
        @Verb.Argument(name = "splits", description = "Consumer partitions, 1..256") int splits,
        @Verb.Argument(name = "samples", description = "Samples per partition, 1..64")
            int samples) {
      return org.integratedmodelling.klab.runtime.storage.StorageReadInspector.check(
          contextScope(context), observation, curve, splits, samples);
    }

    @Verb(
        name = "unitcheck",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description =
            "Check a lazy unit view against an independent factor and offset across storage read routes.")
    public static boolean unitcheck(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "context", description = "Context actor or scope") Object context,
        @Verb.Argument(name = "observation", description = "Committed numeric quality")
            Observation observation,
        @Verb.Argument(name = "unit", description = "Requested ordinary unit") String unit,
        @Verb.Argument(name = "factor", description = "Expected source-to-target multiplier")
            double factor,
        @Verb.Argument(name = "offset", description = "Expected source-to-target offset")
            double offset) {
      return org.integratedmodelling.klab.runtime.storage.StorageReadInspector.unitCheck(
          contextScope(context), observation, unit, factor, offset);
    }

    @Verb(
        name = "celltext",
        executionType = Verb.Type.FUNCTION,
        returns = String.class,
        description =
            "Read one cell through the export view, preserving exact longs and missingness.")
    public static String celltext(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "context", description = "Context actor or context scope")
            Object context,
        @Verb.Argument(
                name = "observation",
                description = "Committed quality or detached quality query")
            Observation observation,
        @Verb.Argument(name = "curve", description = "Supported fill curve constant")
            org.integratedmodelling.klab.api.data.Data.FillCurve curve,
        @Verb.Argument(name = "offset", description = "Zero-based consumer traversal offset")
            long offset) {
      return org.integratedmodelling.klab.runtime.storage.StorageReads.text(
          observation, contextScope(context), null, curve, offset);
    }

    @Verb(
        name = "cellcheck",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description =
            "Compare one finite numeric export-view cell in double precision with an explicit absolute tolerance; missing values fail.")
    public static boolean cellcheck(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "context", description = "Context actor or scope") Object context,
        @Verb.Argument(
                name = "observation",
                description = "Committed numeric quality or detached quality query")
            Observation observation,
        @Verb.Argument(name = "curve", description = "Consumer fill curve") Data.FillCurve curve,
        @Verb.Argument(name = "offset", description = "Zero-based consumer traversal offset")
            long offset,
        @Verb.Argument(name = "expected", description = "Finite expected numeric value")
            double expected,
        @Verb.Argument(name = "tolerance", description = "Finite nonnegative absolute tolerance")
            double tolerance) {
      return ObservationInspector.numericCell(
          celltext(scope, context, observation, curve, offset), expected, tolerance);
    }

    @Verb(
        name = "schedulecheck",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description =
            "Check one model cadence, exact UTC bounds and durable temporal commit count.")
    public static boolean schedulecheck(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "context", description = "Context actor or scope") Object context,
        @Verb.Argument(name = "process", description = "Committed process") Observation process,
        @Verb.Argument(name = "step", description = "Cadence multiplier") double step,
        @Verb.Argument(name = "unit", description = "Calendar or regular time unit")
            org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time.Resolution.Type
                unit,
        @Verb.Argument(name = "start", description = "Expected ISO-8601 start") String start,
        @Verb.Argument(name = "end", description = "Expected ISO-8601 end") String end,
        @Verb.Argument(name = "count", description = "Exact committed transition count")
            int count) {
      return org.integratedmodelling.klab.runtime.storage.TemporalInspector.scheduleCheck(
          contextScope(context), process, step, unit, start, end, count);
    }

    @Verb(
        name = "eventboundarycheck",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description = "Check the callbacks and committed boundaries of a random test event that outlived its generating month.")
    public static boolean eventboundarycheck(
        RuntimeAgent.Scope caller,
        @Verb.Argument(name = "context", description = "Focused testcase context") Object context,
        @Verb.Argument(name = "events", description = "Committed collective event instantiator")
            Observation events) {
      var scope = contextScope(context);
      NativeTestFixtures.requireEvidenceAccess(caller, scope);
      // A failed submission is a non-null empty observation. Do not enumerate it or hide its
      // original diagnostics behind a member-lookup exception.
      if (events == null || events.isEmpty() || events.getObservable() == null
          || events.getObservable().getSemantics() == null
          || !events.getObservable().is(SemanticType.EVENT)
          || !events.getObservable().getSemantics().isCollective()) {
        Console.println(caller, "Cannot check event boundaries: expected a non-empty collective event",
            events == null ? "" : events.getNotifications());
        return false;
      }
      var members = scope.getService(RuntimeService.class).getMembers(events, scope);
      int outliving = 0;
      int paired = 0;
      String verified = null;
      for (var member : members) {
        var identity = org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl
            .logicalUrn(member.getUrn());
        if (identity == null || !identity.startsWith("random:event/" + events.getId() + "/")) {
          continue;
        }
        var identityParts = identity.split("/");
        if (identityParts.length != 5) continue;
        long intervalStart = Long.parseLong(identityParts[2]);
        long intervalEnd = Long.parseLong(identityParts[3]);
        var period = Scale.create(member.getGeometry()).getTime();
        if (period == null || period.getStart() == null || period.getEnd() == null) continue;
        long start = period.getStart().getMilliseconds();
        long end = period.getEnd().getMilliseconds();
        if (start < intervalStart || start >= intervalEnd) continue;
        var metadata = member.getMetadata();
        if (end > intervalEnd) outliving++;
        if (metadata.get(NativeTestFixtures.EVENT_START) instanceof Number actualStart
            && metadata.get(NativeTestFixtures.EVENT_END) instanceof Number actualEnd
            && actualStart.longValue() == start
            && actualEnd.longValue() == end
            && Boolean.TRUE.equals(metadata.get(ObservedEvent.STARTED))
            && Boolean.TRUE.equals(metadata.get(ObservedEvent.ENDED))) {
          paired++;
          if (end > intervalEnd && verified == null) {
            verified = "START " + Instant.ofEpochMilli(start) + ", generating interval end "
                + Instant.ofEpochMilli(intervalEnd) + ", END " + Instant.ofEpochMilli(end);
          }
        }
      }
      Console.println(caller, "Generated events " + members.size() + ", outlived their interval "
          + outliving + ", both callbacks committed " + paired);
      if (verified != null) Console.println(caller, verified);
      return verified != null;
    }

    @Verb(
        name = "relativecheck",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description =
            "Check all covered numeric cells against INIT+n*delta, preserving missingness.")
    public static boolean relativecheck(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "context", description = "Context actor or scope") Object context,
        @Verb.Argument(name = "process", description = "Committed process") Observation process,
        @Verb.Argument(name = "quality", description = "Affected numeric quality")
            Observation quality,
        @Verb.Argument(name = "count", description = "Exact transition count") int count,
        @Verb.Argument(name = "delta", description = "Expected change per transition") double delta,
        @Verb.Argument(
                name = "tolerance",
                description = "Absolute tolerance; minimum four double ULPs")
            double tolerance) {
      return org.integratedmodelling.klab.runtime.storage.TemporalInspector.relativeCheck(
          contextScope(context), process, quality, count, delta, tolerance);
    }

    @Verb(
        name = "processprovenance",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description =
            "Check existence-only process provenance, actual observer and no INIT storage for creates qualities.")
    public static boolean processprovenance(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "context", description = "Context actor or scope") Object context,
        @Verb.Argument(name = "process", description = "Committed process") Observation process) {
      return org.integratedmodelling.klab.runtime.storage.TemporalInspector.provenanceCheck(
          contextScope(context), process);
    }

    @Verb(
        name = "apply",
        executionType = Verb.Type.SUPPLIER,
        returns = RuntimeService.OperationReceipt.class,
        description =
            "Apply an UPDATE directive through the native test-only runtime capability; returns a committed receipt, never an observation.")
    public static CompletableFuture<RuntimeService.OperationReceipt> apply(
        RuntimeAgent.Scope caller,
        @Verb.Argument(name = "context", description = "Context actor or scope") Object context,
        @Verb.Argument(name = "directive", description = "Observable or semantic directive literal")
            Object directive,
        @Verb.Argument(name = "support", description = "Explicit operation geometry")
            Geometry support,
        @Verb.Argument(name = "options", description = "Submission scope options")
            Object... options) {
      // Gate before context conversion, options, semantic lookup or native service access.
      if (!(caller instanceof TestCaseBase.TestCaseScope))
        throw new IllegalArgumentException(
            "inspector.apply requires an actual testcase execution scope");
      if (options != null)
        for (var option : options)
          if (!(option instanceof Metadata))
            throw new IllegalArgumentException("apply options require metadata");
      var selected =
          ContextActorSupport.submissionScope(
              contextScope(context), ContextActorSupport.metadata(options));
      if (!(selected.getService(RuntimeService.class) instanceof RuntimeService.Testing testing))
        throw new IllegalArgumentException(
            "inspector.apply requires a native test runtime capability");
      Observable observable;
      if (directive instanceof Observable value) observable = value;
      else {
        String definition =
            directive instanceof KimObservable value
                ? value.getUrn()
                : directive instanceof KimConcept value ? value.getUrn() : null;
        if (definition == null || definition.isBlank())
          throw new IllegalArgumentException(
              "apply requires an observable or semantic directive literal");
        observable = selected.getService(Reasoner.class).resolveObservable(definition);
      }
      if (observable == null)
        throw new IllegalArgumentException("Cannot resolve operation directive");
      if (support == null || support.isEmpty())
        throw new IllegalArgumentException("apply requires explicit nonempty support geometry");
      var provenance =
          selected.getDigitalTwin().getKnowledgeGraph().requireAgent(caller.getAgent().getName());
      var operationScope =
          selected.withResolutionConstraints(
              ResolutionConstraint.of(ResolutionConstraint.Type.Provenance, provenance));
      return testing.applyForTesting(observable, support, operationScope, caller);
    }

    @Verb(
        name = "observercheck",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description =
            "Check a known actual observer selection, persisted concrete Agent identity and successful observer submission/resolution provenance.")
    public static boolean observercheck(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "context", description = "Context actor or scope") Object context,
        @Verb.Argument(
                name = "observation",
                description = "Committed observation whose observer is checked")
            Observation observation,
        @Verb.Argument(
                name = "observer",
                description = "Expected concrete Agent, or null for recorded no-observer selection")
            Observation observer) {
      return ObservationInspector.observerCheck(contextScope(context), observation, observer);
    }

    @Verb(
        name = "membersnapshot",
        executionType = Verb.Type.FUNCTION,
        returns = ObservationInspector.MemberSnapshot.class,
        description =
            "Capture committed native cohort member identities, semantics, geometry and attribution.")
    public static ObservationInspector.MemberSnapshot membersnapshot(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "context", description = "Context actor or scope") Object context,
        @Verb.Argument(name = "producer", description = "Instantiated collection producer")
            Observation producer) {
      return ObservationInspector.snapshot(contextScope(context), producer);
    }

    @Verb(
        name = "nativesnapshot",
        executionType = Verb.Type.FUNCTION,
        returns = ObservationInspector.NativeSnapshot.class,
        description =
            "Capture committed native observations, cohorts and contextualization provenance, including an empty context.")
    public static ObservationInspector.NativeSnapshot nativesnapshot(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "context", description = "Context actor or scope") Object context) {
      return ObservationInspector.nativeSnapshot(contextScope(context));
    }

    @Verb(
        name = "nativeunchanged",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description =
            "Require unchanged committed native identity, semantics, geometry, cohort membership and contextualization provenance.")
    public static boolean nativeunchanged(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "context", description = "Context actor or scope") Object context,
        @Verb.Argument(name = "before", description = "Native snapshot from the same context")
            ObservationInspector.NativeSnapshot before) {
      return ObservationInspector.nativeUnchanged(contextScope(context), before);
    }

    @Verb(
        name = "fixtures",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description =
            "Grant a private local fixture permit to an actual testcase-owned native context; never available through flags or remote clients.")
    public static boolean fixtures(
        RuntimeAgent.Scope caller,
        @Verb.Argument(name = "context", description = "Registered testcase-owned context")
            Object context) {
      if (!(caller instanceof TestCaseBase.TestCaseScope))
        throw new IllegalArgumentException("Native fixtures require an actual testcase scope");
      return NativeTestFixtures.grant(caller, contextScope(context));
    }

    @Verb(
        name = "clearfixtures",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description = "Revoke this testcase's private native fixture permit.")
    public static boolean clearfixtures(
        RuntimeAgent.Scope caller,
        @Verb.Argument(name = "context", description = "Registered testcase-owned context")
            Object context) {
      if (!(caller instanceof TestCaseBase.TestCaseScope))
        throw new IllegalArgumentException("Native fixtures require an actual testcase scope");
      return NativeTestFixtures.clear(caller, contextScope(context));
    }

    @Verb(name = "awaitcycles", executionType = Verb.Type.FUNCTION, returns = Boolean.class,
        description = "Wait for admitted resolution and its consequences before testcase teardown.")
    public static boolean awaitcycles(
        RuntimeAgent.Scope caller,
        @Verb.Argument(name = "context", description = "Original testcase context") Object context) {
      var scope = contextScope(context);
      NativeTestFixtures.requireEvidenceAccess(caller, scope);
      // Waiting from a cycle owner would block the very work that releases the barrier.
      if (!(scope instanceof org.integratedmodelling.klab.services.scopes.ServiceContextScope local)
          || local.getResolutionCycle() != null || local.getCurrentTransaction() != null
          || !(local.getDigitalTwin() instanceof NativeTestFixtures.PendingResolution pending))
        throw new IllegalArgumentException("Expected an idle local testcase scope");
      pending.awaitPendingResolution();
      return !scope.isInterrupted();
    }

    @Verb(name = "awaitrestart", executionType = Verb.Type.FUNCTION, returns = Boolean.class,
        description = "Wait in a permitted testcase for Resources to restart and a new semantic generation to become ready.")
    public static boolean awaitrestart(
        RuntimeAgent.Scope caller,
        @Verb.Argument(name = "context", description = "Original testcase context") Object context) {
      var scope = contextScope(context);
      NativeTestFixtures.requireEvidenceAccess(caller, scope);
      // The service monitors already maintain these statuses. Never retain a resolution
      // cycle here, as doing so could itself prevent acceptance of the replacement.
      var start = System.nanoTime();
      var before = scope.getService(Reasoner.class).status().getMetadata().get("semantic.validation");
      if (!(before instanceof String prior) || !prior.endsWith(":ready")) return false;
      while (!scope.isInterrupted() && System.nanoTime() - start < TimeUnit.MINUTES.toNanos(50)) {
        try {
          TimeUnit.SECONDS.sleep(5);
          // A stopped client drops out of getServices. getService would throw here.
          var resources = scope.getServices(ResourcesService.class).stream()
              .filter(s -> org.integratedmodelling.klab.api.services.KlabService.Type.RESOURCES
                  .localServiceUrl().equals(s.getUrl())).findFirst().orElse(null);
          var reasoner = scope.getServices(Reasoner.class).stream().findFirst().orElse(null);
          if (resources == null || reasoner == null) continue;
          var catalog = resources.status();
          if (!catalog.isAvailable() || !catalog.isOperational()
              || catalog.getUptimeMs() > TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)) continue;
          var semantic = reasoner.status();
          if (semantic.isAvailable() && semantic.isOperational()
              // An earlier generation can remain available while its successor is pending.
              && semantic.getMetadata().get("semantic.candidate") instanceof Map<?, ?> candidate
              && "VALID".equals(candidate.get("logicalStatus"))
              && semantic.getMetadata().get("semantic.validation") instanceof String next
              && next.endsWith(":ready") && !next.equals(prior)) return true;
        } catch (InterruptedException stopped) {
          Thread.currentThread().interrupt();
          return false;
        }
      }
      return false;
    }

    @Verb(name = "distributed", executionType = Verb.Type.FUNCTION, returns = Boolean.class,
        description = "Check a permitted distributed result's native parents, initialization values and maximum.")
    public static boolean distributed(
        RuntimeAgent.Scope caller,
        @Verb.Argument(name = "context", description = "Original testcase context") Object context,
        @Verb.Argument(name = "observation", description = "Virtual measurement result") Observation observation,
        @Verb.Argument(name = "count", description = "Expected selected members") int count,
        @Verb.Argument(name = "maximum", description = "Expected maximum for nonempty selection") double maximum) {
      var scope = contextScope(context);
      NativeTestFixtures.requireEvidenceAccess(caller, scope);
      return NativeTestFixtures.distributed(scope, observation, count, maximum);
    }

    @Verb(name = "projected", executionType = Verb.Type.FUNCTION, returns = Boolean.class,
        description = "Check all covered initialization cells of a permitted numeric fixture result.")
    public static boolean projected(
        RuntimeAgent.Scope caller,
        @Verb.Argument(name = "context", description = "Original testcase context") Object context,
        @Verb.Argument(name = "observation", description = "Ordinary quality result") Observation observation,
        @Verb.Argument(name = "expected", description = "Expected constant value") double expected) {
      var scope = contextScope(context);
      NativeTestFixtures.requireEvidenceAccess(caller, scope);
      return observation != null && !observation.isEmpty()
          && !observation.getMetadata().containsKey(
              org.integratedmodelling.klab.api.knowledge.DistributedQualityBinding.VIEW_KEY)
          && NativeTestFixtures.uniformValue(observation, scope,
              org.integratedmodelling.klab.api.digitaltwin.Scheduler.Event.initialization()) == expected;
    }

    private static org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityCollection.Entry
        distributedEntry(RuntimeAgent.Scope caller, Object context, Observation observation, int index) {
      var scope = contextScope(context);
      NativeTestFixtures.requireEvidenceAccess(caller, scope);
      return org.integratedmodelling.klab.api.knowledge.DistributedQualityView.from(observation)
          .page(scope, index, 1).getFirst();
    }

    @Verb(name = "distributedmember", executionType = Verb.Type.FUNCTION, returns = Observation.class,
        description = "Read the visible native member of a permitted distributed result.")
    public static Observation distributedmember(
        RuntimeAgent.Scope caller,
        @Verb.Argument(name = "context", description = "Original testcase context") Object context,
        @Verb.Argument(name = "observation", description = "Virtual measurement result") Observation observation,
        @Verb.Argument(name = "index", description = "Zero-based discovery position") int index) {
      return distributedEntry(caller, context, observation, index).getMember();
    }

    @Verb(name = "distributedquality", executionType = Verb.Type.FUNCTION, returns = Observation.class,
        description = "Read the visible native quality of a permitted distributed result.")
    public static Observation distributedquality(
        RuntimeAgent.Scope caller,
        @Verb.Argument(name = "context", description = "Original testcase context") Object context,
        @Verb.Argument(name = "observation", description = "Virtual measurement result") Observation observation,
        @Verb.Argument(name = "index", description = "Zero-based discovery position") int index) {
      return distributedEntry(caller, context, observation, index).getQuality();
    }

    @Verb(
        name = "fixturecount",
        executionType = Verb.Type.FUNCTION,
        returns = Long.class,
        description =
            "Read this testcase's in-memory fixture invocation evidence; evidence survives a deliberate transaction rollback.")
    public static long fixturecount(
        RuntimeAgent.Scope caller,
        @Verb.Argument(name = "context", description = "Registered testcase-owned context")
            Object context,
        @Verb.Argument(
                name = "name",
                description =
                    "Counter for native discovery, classification, measured, projected, projectedMembers or other fixture work")
            String name) {
      if (!(caller instanceof TestCaseBase.TestCaseScope))
        throw new IllegalArgumentException("Native fixtures require an actual testcase scope");
      return NativeTestFixtures.count(caller, contextScope(context), name);
    }

    @Verb(
        name = "preparecatalog",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description =
            "Native testcase SETUP only: prepare one empty durable native Subject or Agent catalog through the existing public native Runtime routine; create no observation or completion.")
    public static boolean preparecatalog(
        RuntimeAgent.Scope caller,
        @Verb.Argument(
                name = "context",
                description =
                    "Active testcase-owned context with an existing private fixture permit and no current transaction")
            Object context,
        @Verb.Argument(
                name = "semantics",
                description =
                    "Concrete singular native Subject or Agent semantic literal, Concept or legacy definition")
            Object semantics) {
      if (!(caller instanceof TestCaseBase.TestCaseScope))
        throw new IllegalArgumentException(
            "Native catalog setup requires an actual testcase scope");
      return NativeTestFixtures.prepareCatalog(
          caller, contextScope(context), semanticConceptDefinition(semantics));
    }

    @Verb(
        name = "selectioncheck",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description =
            "Check a virtual collective selection against current native source completion, predicates, member identities, observer and enumeration.")
    public static boolean selectioncheck(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "context", description = "Context actor or scope") Object context,
        @Verb.Argument(
                name = "view",
                description = "Successful virtual collective selection, including zero members")
            Observation view,
        @Verb.Argument(
                name = "expected",
                description =
                    "Expected complete collective semantic literal, Concept or legacy definition")
            Object expected) {
      return ObservationInspector.selectionCheck(
          contextScope(context), view, semanticConceptDefinition(expected));
    }

    @Verb(
        name = "consequencerole",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description =
            "Wait bounded milliseconds for an exact committed consequence role and its matching source/rule/recipient audit; never resolves or characterizes.")
    public static boolean consequencerole(
        RuntimeAgent.Scope caller,
        @Verb.Argument(name = "context", description = "Context actor or scope") Object context,
        @Verb.Argument(name = "source", description = "Durable conferring source")
            Observation source,
        @Verb.Argument(name = "recipient", description = "Durable substantial recipient")
            Observation recipient,
        @Verb.Argument(
                name = "role",
                description = "Expected exact role semantic literal or Concept")
            Object role,
        @Verb.Argument(
                name = "timeoutMillis",
                description = "Bounded asynchronous assertion wait, 1 to 60000 milliseconds")
            long timeoutMillis)
        throws InterruptedException {
      return ConsequenceInspector.awaitRole(
          contextScope(context), source, recipient, semanticConceptDefinition(role), timeoutMillis);
    }

    @Verb(
        name = "consequencetarget",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description =
            "Wait bounded milliseconds for an already committed consequence target under its bearer; read-only, never resolves a missing target.")
    public static boolean consequencetarget(
        RuntimeAgent.Scope caller,
        @Verb.Argument(name = "context", description = "Context actor or scope") Object context,
        @Verb.Argument(name = "recipient", description = "Durable actual target bearer")
            Observation recipient,
        @Verb.Argument(
                name = "target",
                description = "Expected target semantic literal or Observable")
            Object target,
        @Verb.Argument(
                name = "timeoutMillis",
                description = "Bounded asynchronous assertion wait, 1 to 60000 milliseconds")
            long timeoutMillis)
        throws InterruptedException {
      return ConsequenceInspector.awaitTarget(
          contextScope(context), recipient, semanticConceptDefinition(target), timeoutMillis);
    }

    @Verb(
        name = "configuration",
        executionType = Verb.Type.FUNCTION,
        returns = Observation.class,
        description =
            "Wait bounded milliseconds for a committed detected configuration with typed bearer/cohort placement, exact perspective and ingredient revision, and optional actual modeled completion; never resolves.")
    public static Observation configuration(
        RuntimeAgent.Scope caller,
        @Verb.Argument(name = "context", description = "Context actor or scope") Object context,
        @Verb.Argument(name = "semantics", description = "Exact configuration semantic literal")
            Object semantics,
        @Verb.Argument(
                name = "minimumRevision",
                description = "Minimum actual committed configuration revision")
            long minimumRevision,
        @Verb.Argument(
                name = "modeled",
                description = "Require actual explanatory model completion")
            boolean modeled,
        @Verb.Argument(name = "timeoutMillis", description = "Bounded1..60000ms native read wait")
            long timeoutMillis)
        throws InterruptedException {
      return ConfigurationInspector.await(
          contextScope(context),
          semanticConceptDefinition(semantics),
          minimumRevision,
          modeled,
          timeoutMillis);
    }

    @Verb(
        name = "configurationcheck",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description =
            "Read-only configuration placement/perspective, exact ingredient/current-revision, scientific detection proof and modeled-completion assertion.")
    public static boolean configurationcheck(
        RuntimeAgent.Scope caller,
        @Verb.Argument(name = "context", description = "Context actor or scope") Object context,
        @Verb.Argument(name = "configuration", description = "Durable detected configuration")
            Observation configuration,
        @Verb.Argument(name = "semantics", description = "Exact configuration semantic literal")
            Object semantics,
        @Verb.Argument(
                name = "minimumRevision",
                description = "Minimum actual committed configuration revision")
            long minimumRevision,
        @Verb.Argument(
                name = "modeled",
                description = "Require actual explanatory model completion")
            boolean modeled) {
      return ConfigurationInspector.check(
          contextScope(context),
          configuration,
          semanticConceptDefinition(semantics),
          minimumRevision,
          modeled);
    }

    @Verb(
        name = "configurationsnapshot",
        executionType = Verb.Type.FUNCTION,
        returns = ConfigurationRecomputeInspector.Snapshot.class,
        description =
            "Capture immutable committed configuration history, lineage, managed inputs and current scheduler instant without execution.")
    public static ConfigurationRecomputeInspector.Snapshot configurationsnapshot(
        RuntimeAgent.Scope caller,
        @Verb.Argument(name = "context", description = "Context actor or scope") Object context,
        @Verb.Argument(name = "configuration", description = "Committed modeled configuration")
            Observation configuration) {
      return ConfigurationRecomputeInspector.snapshot(contextScope(context), configuration);
    }

    @Verb(
        name = "configurationrecomputed",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description =
            "Verify one actual Resize transition, same configuration identity, new modeled detection and preserved immutable history without another time advance.")
    public static boolean configurationrecomputed(
        RuntimeAgent.Scope caller,
        @Verb.Argument(name = "context", description = "Context actor or scope") Object context,
        @Verb.Argument(name = "before", description = "Read-only pre-transition snapshot")
            ConfigurationRecomputeInspector.Snapshot before,
        @Verb.Argument(name = "configuration", description = "Current same-identity configuration")
            Observation configuration,
        @Verb.Argument(name = "process", description = "Actual ingredient-changing process")
            Observation process,
        @Verb.Argument(name = "height", description = "Changed ingredient") Observation height,
        @Verb.Argument(name = "width", description = "Unchanged ingredient") Observation width) {
      return ConfigurationRecomputeInspector.recomputed(
          contextScope(context), before, configuration, process, height, width);
    }

    @Verb(
        name = "selectionreplay",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description =
            "Round-trip a selection as JSON and validate it through the normal read-only Runtime query path, preserving sources, selected identities and native state.")
    public static boolean selectionreplay(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "context",
                description = "Context actor or scope owning the selection")
            Object context,
        @Verb.Argument(name = "view", description = "Virtual selection to transport and replay")
            Observation view) {
      return ObservationInspector.selectionReplay(contextScope(context), view);
    }

    @Verb(
        name = "selectioninput",
        executionType = Verb.Type.FUNCTION,
        returns = Observation.class,
        description =
            "Recover and validate the actual predicate-filtered collective bound to a committed model consumer's local alias.")
    public static Observation selectioninput(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "context", description = "Context actor or scope") Object context,
        @Verb.Argument(
                name = "consumer",
                description = "Committed observation produced by the consuming model")
            Observation consumer,
        @Verb.Argument(name = "alias", description = "Model-local input binding name")
            String alias) {
      return ObservationInspector.selectionInput(contextScope(context), consumer, alias);
    }

    @Verb(
        name = "classificationcheck",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description =
            "Verify in-place concrete classification, unchanged member identity/geometry and committed attribution.")
    public static boolean classificationcheck(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "context", description = "Context actor or scope") Object context,
        @Verb.Argument(
                name = "before",
                description = "Member snapshot captured before classification")
            ObservationInspector.MemberSnapshot before,
        @Verb.Argument(
                name = "family",
                description =
                    "Expected predicate family semantic literal, Concept or legacy definition")
            Object family) {
      return ObservationInspector.classificationCheck(
          contextScope(context), before, semanticConceptDefinition(family));
    }

    @Verb(
        name = "classificationcheckfor",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description =
            "Verify committed in-place classification for an explicit requested predicate and its lexical family, preserving member identity, geometry and attribution evidence.")
    public static boolean classificationcheckfor(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "context", description = "Context actor or scope") Object context,
        @Verb.Argument(
                name = "before",
                description = "Member snapshot captured before classification")
            ObservationInspector.MemberSnapshot before,
        @Verb.Argument(name = "requested", description = "Predicate requested by the operation")
            Object requested,
        @Verb.Argument(name = "family", description = "Explicit lexical family of the request")
            Object family) {
      return ObservationInspector.classificationCheckFor(
          contextScope(context),
          before,
          semanticConceptDefinition(requested),
          semanticConceptDefinition(family));
    }

    @Verb(
        name = "failed",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description =
            "Require an explicit empty, unassigned, zero-coverage submission response carrying an error notification. Null captures and successful empty selections do not pass; assert nativeunchanged separately for rollback.")
    public static boolean failed(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "observation", description = "Submission response", optional = true)
            Observation observation) {
      return ObservationInspector.submissionFailed(observation);
    }

    @Verb(
        name = "classificationnoop",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description =
            "Verify successful existing-member classification with unchanged identities, semantics and attribution.")
    public static boolean classificationnoop(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "context", description = "Context actor or scope") Object context,
        @Verb.Argument(name = "before", description = "Snapshot of already classified members")
            ObservationInspector.MemberSnapshot before,
        @Verb.Argument(
                name = "family",
                description =
                    "Expected predicate family semantic literal, Concept or legacy definition")
            Object family) {
      return ObservationInspector.classificationNoop(
          contextScope(context), before, semanticConceptDefinition(family));
    }

    @Verb(
        name = "classificationnoopfor",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description =
            "Check one successful EXISTING-only classification audit for an explicit requested predicate and lexical family, with unchanged native members and attribution.")
    public static boolean classificationnoopfor(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "context", description = "Context actor or scope") Object context,
        @Verb.Argument(name = "before", description = "Snapshot of already classified members")
            ObservationInspector.MemberSnapshot before,
        @Verb.Argument(name = "requested", description = "Predicate requested by the operation")
            Object requested,
        @Verb.Argument(name = "family", description = "Explicit lexical family of the request")
            Object family) {
      return ObservationInspector.classificationNoopFor(
          contextScope(context),
          before,
          semanticConceptDefinition(requested),
          semanticConceptDefinition(family));
    }

    @Verb(
        name = "relationshipscheck",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description =
            "Verify directed relationship members, semantic endpoints, ordered participant links and geometry.")
    public static boolean relationshipscheck(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "context", description = "Context actor or scope") Object context,
        @Verb.Argument(name = "producer", description = "Relationship collection producer")
            Observation producer,
        @Verb.Argument(
                name = "relationship",
                description =
                    "Expected relationship semantic literal, Concept or legacy definition")
            Object relationship) {
      return ObservationInspector.relationshipsCheck(
          contextScope(context), producer, semanticConceptDefinition(relationship));
    }

    /**
     * Concept-assertion boundary only: the inspector resolves this definition to a canonical
     * Concept. Observable production requirements and model-local names are not semantic input.
     * Keep this separate from apply(), whose complete observable is an execution directive.
     */
    static String semanticConceptDefinition(Object value) {
      String definition;
      if (value instanceof Concept concept) definition = concept.getUrn();
      else if (value instanceof Observable observable)
        return semanticConceptDefinition(observable.getSemantics());
      else if (value instanceof KimObservable observable)
        return semanticConceptDefinition(observable.getSemantics());
      else if (value instanceof KimConcept concept) definition = concept.getUrn();
      else if (value instanceof String legacy) definition = legacy;
      else
        throw new IllegalArgumentException(
            "Expected an inspector semantic literal, Concept or legacy concept definition");
      if (definition == null || definition.isBlank())
        throw new IllegalArgumentException(
            "Inspector concept semantics must have a nonblank definition");
      return definition;
    }

    @Verb(
        name = "gridcheck",
        executionType = Verb.Type.FUNCTION,
        returns = Boolean.class,
        description =
            "Check a bounded rectangular grid against independent native cell/value and physical-coordinate oracles.")
    public static boolean gridcheck(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "context", description = "Context actor or scope") Object context,
        @Verb.Argument(name = "observation", description = "Committed numeric grid quality")
            Observation observation,
        @Verb.Argument(
                name = "expectedGeometry",
                description = "Explicit regular S2 bbox, dimensions and CRS")
            String expectedGeometry) {
      return org.integratedmodelling.klab.runtime.storage.GridInspector.check(
          contextScope(context), observation, expectedGeometry);
    }

    private static boolean sameAsset(RuntimeAsset left, RuntimeAsset right) {
      return left != null
          && (left == right
              || (left.getId() != -1 && right.getId() != -1 && left.getId() == right.getId())
              || (left.getId() == -1
                  && right.getId() == -1
                  && left.getTransientId() != 0
                  && left.getTransientId() == right.getTransientId()));
    }
  }

  @Actor(name = "log", description = "Logging actor")
  public static class Logger {

    @Verb(
        name = "info",
        executionType = Verb.Type.FUNCTION,
        description =
            "Log messages at info level through the calling scope, falling back to the global logger when no service scope is available.")
    public static void info(RuntimeAgent.Scope scope, Object... messages) {
      var uscope = scope.getScope();
      if (uscope != null) {
        uscope.info(messages);
      } else {
        Logging.INSTANCE.info(messages);
      }
    }

    @Verb(
        name = "error",
        executionType = Verb.Type.FUNCTION,
        description =
            "Log messages at error level through the calling scope, falling back to the global logger when no service scope is available.")
    public static void error(RuntimeAgent.Scope scope, Object... messages) {
      var uscope = scope.getScope();
      if (uscope != null) {
        uscope.error(messages);
      } else {
        Logging.INSTANCE.error(messages);
      }
    }

    @Verb(
        name = "warning",
        executionType = Verb.Type.FUNCTION,
        description =
            "Log messages at warning level through the calling scope, falling back to the global logger when no service scope is available.")
    public static void warning(RuntimeAgent.Scope scope, Object... messages) {
      var uscope = scope.getScope();
      if (uscope != null) {
        uscope.warn(messages);
      } else {
        Logging.INSTANCE.warn(messages);
      }
    }

    @Verb(
        name = "debug",
        executionType = Verb.Type.FUNCTION,
        description =
            "Log messages at debug level through the calling scope, falling back to the global logger when no service scope is available.")
    public static void debug(RuntimeAgent.Scope scope, Object... messages) {
      var uscope = scope.getScope();
      if (uscope != null) {
        uscope.debug(messages);
      } else {
        Logging.INSTANCE.debug(messages);
      }
    }

    // TODO emitter that catches log entries from the code with pattern

  }

  @Actor(
      name = "strings",
      description =
          "Null-safe string conversion, inspection, searching, splitting, joining and formatting functions.")
  public static class Strings {

    @Verb(
        name = "lowercase",
        executionType = Verb.Type.FUNCTION,
        description =
            "Convert text to lowercase using the locale-independent root locale; preserve `null`.")
    public static String lowercase(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "text", description = "Text to convert") String text) {
      return text == null ? null : text.toLowerCase(Locale.ROOT);
    }

    @Verb(
        name = "uppercase",
        executionType = Verb.Type.FUNCTION,
        description =
            "Convert text to uppercase using the locale-independent root locale; preserve `null`.")
    public static String uppercase(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "text", description = "Text to convert") String text) {
      return text == null ? null : text.toUpperCase(Locale.ROOT);
    }

    @Verb(
        name = "capitalize",
        executionType = Verb.Type.FUNCTION,
        description = "Capitalize the first character using the shared string utility.")
    public static String capitalize(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "text", description = "Text whose first character is capitalized")
            String text) {
      return org.integratedmodelling.klab.api.utils.Utils.Strings.capitalize(text);
    }

    @Verb(
        name = "labelize",
        executionType = Verb.Type.FUNCTION,
        description =
            "Convert an identifier into a readable label using the shared string utility; preserve `null`.")
    public static String labelize(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "identifier", description = "Identifier to turn into a label")
            String identifier) {
      return identifier == null
          ? null
          : org.integratedmodelling.klab.api.utils.Utils.Strings.labelizeIdentifier(identifier);
    }

    @Verb(
        name = "trim",
        executionType = Verb.Type.FUNCTION,
        description = "Strip leading and trailing whitespace; preserve `null`.")
    public static String trim(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "text", description = "Text to strip at both ends") String text) {
      return text == null ? null : text.strip();
    }

    @Verb(
        name = "normalize",
        executionType = Verb.Type.FUNCTION,
        description =
            "Strip leading and trailing whitespace and replace internal whitespace runs with single spaces; preserve `null`.")
    public static String normalize(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "text",
                description = "Text to trim and normalize to single internal spaces")
            String text) {
      return text == null
          ? null
          : org.integratedmodelling.klab.api.utils.Utils.Strings.replaceWhitespace(
              text.strip(), " ");
    }

    @Verb(
        name = "length",
        executionType = Verb.Type.FUNCTION,
        description = "Return the text length; return zero for `null`.")
    public static int length(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "text", description = "Text whose length is returned") String text) {
      return org.integratedmodelling.klab.api.utils.Utils.Strings.length(text);
    }

    @Verb(
        name = "isempty",
        executionType = Verb.Type.FUNCTION,
        description = "Return whether text is `null` or empty.")
    public static boolean isEmpty(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "text", description = "Text to test", optional = true) String text) {
      return org.integratedmodelling.klab.api.utils.Utils.Strings.isEmpty(text);
    }

    @Verb(
        name = "contains",
        executionType = Verb.Type.FUNCTION,
        description = "Test for a literal fragment; return `false` if either argument is `null`.")
    public static boolean contains(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "text", description = "Text to search") String text,
        @Verb.Argument(name = "fragment", description = "Literal fragment to find")
            String fragment) {
      return text != null && fragment != null && text.contains(fragment);
    }

    @Verb(
        name = "startswith",
        executionType = Verb.Type.FUNCTION,
        description = "Test for a literal prefix; return `false` if either argument is `null`.")
    public static boolean startsWith(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "text", description = "Text to inspect") String text,
        @Verb.Argument(name = "prefix", description = "Literal prefix") String prefix) {
      return text != null && prefix != null && text.startsWith(prefix);
    }

    @Verb(
        name = "endswith",
        executionType = Verb.Type.FUNCTION,
        description = "Test for a literal suffix; return `false` if either argument is `null`.")
    public static boolean endsWith(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "text", description = "Text to inspect") String text,
        @Verb.Argument(name = "suffix", description = "Literal suffix") String suffix) {
      return text != null && suffix != null && text.endsWith(suffix);
    }

    @Verb(
        name = "equalsignorecase",
        executionType = Verb.Type.FUNCTION,
        description = "Compare text ignoring case; two `null` values are equal.")
    public static boolean equalsIgnoreCase(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "text", description = "First text") String text,
        @Verb.Argument(name = "other", description = "Text to compare") String other) {
      return text == null ? other == null : other != null && text.equalsIgnoreCase(other);
    }

    @Verb(
        name = "indexof",
        executionType = Verb.Type.FUNCTION,
        description =
            "Return the zero-based index of the first literal fragment, or `-1` if absent or either argument is `null`.")
    public static int indexOf(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "text", description = "Text to search") String text,
        @Verb.Argument(name = "fragment", description = "Literal fragment to find")
            String fragment) {
      return text == null || fragment == null ? -1 : text.indexOf(fragment);
    }

    @Verb(
        name = "count",
        executionType = Verb.Type.FUNCTION,
        description =
            "Count nonoverlapping occurrences of a literal fragment using the shared string utility.")
    public static int count(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "text", description = "Text to search") String text,
        @Verb.Argument(name = "fragment", description = "Literal fragment to count")
            String fragment) {
      return org.integratedmodelling.klab.api.utils.Utils.Strings.countMatches(text, fragment);
    }

    @Verb(
        name = "matches",
        executionType = Verb.Type.FUNCTION,
        description =
            "Test whether the entire text matches a Java regular expression; return `false` for null arguments. Invalid patterns raise an error.")
    public static boolean matches(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "text", description = "Text to test") String text,
        @Verb.Argument(name = "regex", description = "Java regular expression") String regex) {
      return text != null && regex != null && Pattern.matches(regex, text);
    }

    @Verb(
        name = "replace",
        executionType = Verb.Type.FUNCTION,
        description =
            "Replace every literal target occurrence. A null replacement removes matches; null text or target leaves the text unchanged.")
    public static String replace(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "text", description = "Text to modify") String text,
        @Verb.Argument(name = "target", description = "Literal text to replace") String target,
        @Verb.Argument(name = "replacement", description = "Replacement text") String replacement) {
      return text == null || target == null
          ? text
          : text.replace(target, replacement == null ? "" : replacement);
    }

    @Verb(
        name = "substring",
        executionType = Verb.Type.FUNCTION,
        description =
            "Return text between inclusive start and exclusive end indices. Negative indices count from the end; bounds are clamped and reversed bounds return empty text. Preserve `null`.")
    public static String substring(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "text", description = "Source text") String text,
        @Verb.Argument(name = "start", description = "Inclusive start index") int start,
        @Verb.Argument(name = "end", description = "Exclusive end index") int end) {
      return org.integratedmodelling.klab.api.utils.Utils.Strings.substring(text, start, end);
    }

    @Verb(
        name = "split",
        executionType = Verb.Type.FUNCTION,
        description =
            "Split by a literal separator, preserving empty fields. Null text returns an empty list; null or empty separators split into Unicode code points.")
    public static List<String> split(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "text", description = "Text to split") String text,
        @Verb.Argument(name = "separator", description = "Literal separator") String separator) {
      if (text == null) {
        return List.of();
      }
      if (separator == null || separator.isEmpty()) {
        return text.codePoints().mapToObj(Character::toString).toList();
      }
      return List.of(text.split(Pattern.quote(separator), -1));
    }

    @Verb(
        name = "tokenize",
        executionType = Verb.Type.FUNCTION,
        description =
            "Split text on whitespace while preserving quoted phrases; null text returns an empty list.")
    public static List<String> tokenize(
        RuntimeAgent.Scope scope,
        @Verb.Argument(
                name = "text",
                description = "Text to split on whitespace while preserving quoted phrases")
            String text) {
      return text == null
          ? List.of()
          : List.copyOf(org.integratedmodelling.klab.api.utils.Utils.Strings.tokenize(text));
    }

    @Verb(
        name = "join",
        executionType = Verb.Type.FUNCTION,
        description =
            "Join rendered values with a separator. Null values render as `null`; a null separator means no separator and a null iterable returns empty text.")
    public static String join(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "values", description = "Values to join") Iterable<?> values,
        @Verb.Argument(name = "separator", description = "Separator placed between values")
            String separator) {
      if (values == null) {
        return "";
      }
      var builder = new StringBuilder();
      for (var value : values) {
        if (!builder.isEmpty()) {
          builder.append(separator == null ? "" : separator);
        }
        builder.append(String.valueOf(value));
      }
      return builder.toString();
    }

    @Verb(
        name = "concat",
        executionType = Verb.Type.FUNCTION,
        description =
            "Concatenate rendered values without separators. Null elements render as `null`; a null argument array returns empty text.")
    public static String concat(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "values", description = "Values to concatenate") Object... values) {
      if (values == null) {
        return "";
      }
      var builder = new StringBuilder();
      for (var value : values) {
        builder.append(String.valueOf(value));
      }
      return builder.toString();
    }

    @Verb(
        name = "repeat",
        executionType = Verb.Type.FUNCTION,
        description =
            "Repeat text the requested number of times; negative counts return empty text and null text stays null.")
    public static String repeat(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "text", description = "Text to repeat") String text,
        @Verb.Argument(name = "times", description = "Number of repetitions") int times) {
      return text == null ? null : text.repeat(Math.max(0, times));
    }

    @Verb(
        name = "abbreviate",
        executionType = Verb.Type.FUNCTION,
        description =
            "Abbreviate text to a maximum width with an ellipsis using the shared string utility. Null stays null; too-small widths are invalid.")
    public static String abbreviate(
        RuntimeAgent.Scope scope,
        @Verb.Argument(name = "text", description = "Text to abbreviate") String text,
        @Verb.Argument(name = "width", description = "Maximum result width") int width) {
      return org.integratedmodelling.klab.api.utils.Utils.Strings.abbreviate(text, width);
    }
  }

  /** TODO: timer.at(datetime-string) timer.in(duration-string, quantity) */
  @Actor(name = "timer", description = "Time event generator")
  public static class Timer {

    /**
     * Supplier of an object at given time. Objects that are not constants must be dereferenced when
     * supplied.
     *
     * @param time
     * @param object
     * @return
     */
    @Verb(
        name = "at",
        executionType = Verb.Type.SUPPLIER,
        description =
            "Supply the given object at the requested time, or the current `TimeInstant` when the object is null. Past times complete immediately.")
    public static CompletableFuture<Object> at(
        RuntimeAgent.Scope scope, TimeInstant time, Object object) {
      Objects.requireNonNull(time, "time");

      return completeAfter(time.getMilliseconds() - System.currentTimeMillis(), object);
    }

    /**
     * Supplier of an object after a given interval from method call. Objects that are not constants
     * must be dereferenced when supplied.
     *
     * @param time
     * @param optionalObject
     * @return
     */
    @Verb(
        name = "in",
        executionType = Verb.Type.SUPPLIER,
        description =
            "Supply the first optional object after a temporal quantity, or the current `TimeInstant` when omitted or null. Nonpositive delays complete immediately; supported units: `ms`, `s`, `sec`, `min`, `h`, `hr`, `d`.")
    public static CompletableFuture<Object> in(
        RuntimeAgent.Scope scope, Quantity time, Object... optionalObject) {

      Objects.requireNonNull(time, "quantity");
      TimeUnit unit = extractTimeUnit(time);
      long amount = time.getValue().longValue();
      var millis = unit.toMillis(amount);

      if (optionalObject == null || optionalObject.length == 0) {
        return completeAfter(millis, null);
      }

      return completeAfter(millis, optionalObject[0]);
    }

    private static CompletableFuture<Object> completeAfter(long delayMilliseconds, Object object) {

      if (delayMilliseconds <= 0) {
        return CompletableFuture.completedFuture(object == null ? TimeInstant.create() : object);
      }

      var future = new CompletableFuture<Object>();
      var timer = new java.util.Timer(true);
      var task =
          new TimerTask() {
            @Override
            public void run() {
              future.complete(object == null ? TimeInstant.create() : object);
            }
          };
      timer.schedule(task, delayMilliseconds);
      future.whenComplete((value, throwable) -> timer.cancel());
      return future;
    }

    @Verb(
        name = "tick",
        executionType = Verb.Type.EMITTER,
        fires = TimeInstant.class,
        description =
            "Emit `TimeInstant` events immediately and then at fixed intervals until the scope completes. The interval must be positive; supported units: `ms`, `s`, `sec`, `min`, `h`, `hr`, `d`.")
    public static void tick(RuntimeAgent.Scope scope, Quantity quantity) {

      Objects.requireNonNull(quantity, "quantity");

      TimeUnit unit = extractTimeUnit(quantity);
      long amount = quantity.getValue().longValue();

      var timer = new java.util.Timer();
      TimerTask task =
          new TimerTask() {
            @Override
            public void run() {
              scope.doFire(TimeInstant.create());
            }
          };

      timer.scheduleAtFixedRate(task, 0, unit.toMillis(amount));

      // Wait until scope signals completion
      try {
        synchronized (scope) {
          while (!scope.isDone()) {
            scope.wait();
          }
        }
      } catch (InterruptedException e) {
        scope.done(e);
      }
      timer.cancel();
    }

    @Verb(
        name = "random",
        executionType = Verb.Type.EMITTER,
        fires = TimeInstant.class,
        description =
            "Emit `TimeInstant` events at randomized intervals around the given average until the scope completes. Supported units: `ms`, `s`, `sec`, `min`, `h`, `hr`, `d`.")
    public static void random(RuntimeAgent.Scope scope, Quantity quantity) {

      Objects.requireNonNull(quantity, "quantity");

      TimeUnit unit = extractTimeUnit(quantity);
      long amount = quantity.getValue().longValue();

      var timer = new java.util.Timer();
      scheduleRandomTick(scope, timer, unit.toMillis(amount));

      // Wait until scope signals completion
      try {
        synchronized (scope) {
          while (!scope.isDone()) {
            scope.wait();
          }
        }
      } catch (InterruptedException e) {
        scope.done(e);
      }
      timer.cancel();
    }

    private static void scheduleRandomTick(
        RuntimeAgent.Scope scope, java.util.Timer timer, long averageDelayMilliseconds) {

      if (scope.isDone()) {
        return;
      }

      TimerTask task =
          new TimerTask() {
            @Override
            public void run() {
              if (!scope.isDone()) {
                scope.doFire(TimeInstant.create());
              }
              scheduleRandomTick(scope, timer, averageDelayMilliseconds);
            }
          };

      timer.schedule(task, randomDelayMilliseconds(averageDelayMilliseconds));
    }

    private static long randomDelayMilliseconds(long averageDelayMilliseconds) {
      if (averageDelayMilliseconds <= 1) {
        return Math.max(0, averageDelayMilliseconds);
      }

      var minimumDelayMilliseconds = Math.max(1, averageDelayMilliseconds / 2);
      var maximumDelayMilliseconds =
          Math.max(
              minimumDelayMilliseconds + 1, averageDelayMilliseconds + minimumDelayMilliseconds);
      return ThreadLocalRandom.current()
          .nextLong(minimumDelayMilliseconds, maximumDelayMilliseconds);
    }
  }

  private static TimeUnit extractTimeUnit(Quantity quantity) {
    return switch (quantity.getUnit()) {
      case "ms" -> TimeUnit.MILLISECONDS;
      case "s", "sec" -> TimeUnit.SECONDS;
      case "d" -> TimeUnit.DAYS;
      case "min" -> TimeUnit.MINUTES;
      case "h", "hr" -> TimeUnit.HOURS;
      default ->
          throw new KlabIllegalArgumentException("Invalid time unit for quantity: " + quantity);
    };
  }
}
