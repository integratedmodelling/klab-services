package org.integratedmodelling.klab.api.services.resources;

import java.util.ArrayList;
import java.util.List;

/** A document or project discussion with a permanent identity and an ordered reply history. */
public record CommentThread(String id, String project, String document, String documentUrn, String path,
    Anchor anchor, Message original, List<Message> replies, Resolution resolution, long version) {

  public CommentThread {
    replies = replies == null ? List.of() : List.copyOf(replies);
  }

  public record Anchor(String revision, int start, int end) {}
  public record Message(String id, String author, String timestamp, String text) {}
  public record Resolution(String author, String timestamp) {}

  public CommentThread reply(Message message) {
    var updated = new ArrayList<>(replies);
    updated.add(message);
    return new CommentThread(id, project, document, documentUrn, path, anchor, original, updated, null, version + 1);
  }

  public CommentThread resolve(Resolution resolved) {
    return new CommentThread(id, project, document, documentUrn, path, anchor, original, replies, resolved, version + 1);
  }
}
