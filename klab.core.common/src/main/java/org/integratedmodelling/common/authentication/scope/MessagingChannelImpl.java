package org.integratedmodelling.common.authentication.scope;

import java.util.*;

import org.integratedmodelling.klab.api.identities.Federation;
import org.integratedmodelling.klab.api.identities.Identity;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.SessionScope;
import org.integratedmodelling.klab.api.services.runtime.Message;
import org.integratedmodelling.klab.api.services.runtime.MessagingChannel;
import org.integratedmodelling.klab.api.services.runtime.impl.MessageImpl;

/**
 * Abstract base implementation of a messaging channel, providing functionality for sending and
 * receiving messages, managing connections, and setting up messaging queues on a compliant AMQP
 * 0.9.1 broker. This class extends {@link ChannelImpl} and implements the {@link MessagingChannel}
 * interface.
 *
 * <p>The class is designed to enable communication through messaging frameworks by establishing
 * connections, configuring message queues, and facilitating message dispatching to local handlers
 * or through message brokers.
 */
public abstract class MessagingChannelImpl extends ChannelImpl implements MessagingChannel {

  private boolean sender;
  private boolean receiver;
  private AMQPChannel amqpChannel = null;
  // The Runtime registers the root before REST connects a request copy to its context exchange.
  // Never publish upstream hints to a session/user exchange inherited by a scope copy.
  private java.util.concurrent.atomic.AtomicReference<AMQPChannel> contextPublisher;

  //  private static final Map<String, Map<String, List<Consumer<Message>>>> queueConsumers =
  //      new HashMap<>();

  public abstract String getId();

  public MessagingChannelImpl(Identity identity, boolean isSender, boolean isReceiver) {
    super(identity);
    this.sender = isSender;
    this.receiver = isReceiver;
    this.contextPublisher = new java.util.concurrent.atomic.AtomicReference<>();
  }

  protected MessagingChannelImpl(MessagingChannelImpl other) {
    super(other);
    this.amqpChannel = other.amqpChannel;
    this.sender = other.sender;
    this.receiver = other.receiver;
    this.contextPublisher = other instanceof ContextScope ? other.contextPublisher
        : new java.util.concurrent.atomic.AtomicReference<>();
  }

  protected void copyMessagingSetup(MessagingChannelImpl parent) {
    this.amqpChannel = parent.amqpChannel;
    if (this instanceof ContextScope && parent instanceof ContextScope)
      this.contextPublisher = parent.contextPublisher;
    copyListeners(parent);
  }

  @Override
  public Federation getFederation() {
    return amqpChannel == null ? null : amqpChannel.getFederation();
  }

  @Override
  public Message send(Object... args) {
    if (this.sender && this.amqpChannel != null && this.amqpChannel.isOnline()) {
      // dispatch to queue if the queue is there
      var message = Message.create(this, args);
      if (this instanceof ContextScope contextScope
          && message instanceof MessageImpl message1
          && contextScope.getCurrentTransaction() != null) {
        message1.setActivityTransientId(
            contextScope.getCurrentTransaction() == null
                ? null
                : contextScope.getCurrentTransaction().getActivity().getTransientId());
      }
      this.amqpChannel.post(message);
    }
    // this will dispatch to the local handlers
    return super.send(args);
  }

  protected void closeMessaging() {
    if (this.amqpChannel != null) {
      this.amqpChannel.close();
    }
  }

  protected void disconnectMessaging() {
    if (this.amqpChannel != null) {
      this.amqpChannel.disconnect();
    }
  }

  /**
   * Sets up messaging by establishing an AMQP channel and configuring it for the specified queues.
   * This method ensures the messaging system is properly initialized and ready for operation.
   *
   * @param federation the {@link Federation} instance representing the messaging federation context
   * @param queues the collection of {@link Message.Queue} instances to be initialized and
   *     configured
   * @return a collection of {@link Message.Queue} instances that were successfully set up and
   *     connected
   */
  public Collection<Message.Queue> setupMessaging(
      Federation federation, String ownId, Collection<Message.Queue> queues) {

    this.amqpChannel =
        new AMQPChannel(
            federation,
            scopeExchangeId(this, federation, ownId),
            this,
            this.receiver ? this::messageHandler : null);

    var result = setupQueues(queues);
    if (this instanceof ContextScope && Objects.equals(ownId, getId()) && sender)
      contextPublisher.set(amqpChannel);
    return result;
  }

  /** Local listeners and one fanout publication per child, even with multiple open clients. */
  public void publishUpstream(org.integratedmodelling.klab.api.digitaltwin.ContextEvent.UpstreamChange change) {
    if (!(this instanceof ContextScope) || !Objects.equals(change.contextId(), getId()))
      throw new IllegalArgumentException("Invalid upstream event destination");
    var message = Message.create(this, Message.MessageClass.DigitalTwin, Message.MessageType.UpstreamChanged, change);
    var publisher = contextPublisher.get();
    if (publisher != null) publisher.post(message);
    super.send(message);
  }

  /**
   * Contexts and explicitly instrumented sessions own a scope-specific exchange. User channels
   * continue to use the federation exchange.
   */
  static String scopeExchangeId(Object channel, Federation federation, String ownId) {
    return channel instanceof ContextScope || channel instanceof SessionScope
        ? ownId
        : federation.getId();
  }

  private void messageHandler(Message message) {
    for (var listener : getListeners(message.getQueue()).values()) {
      listener.accept(this, message);
    }
  }

  /**
   * Define the queues for messages that we want to listen to or broadcast.
   *
   * @param queues the collection of {@link Message.Queue} instances to be set up
   * @return a collection of {@link Message.Queue} instances that were successfully set up and
   *     connected
   */
  public Collection<Message.Queue> setupQueues(Collection<Message.Queue> queues) {
    if (this.amqpChannel != null) {
      this.amqpChannel.filter(queues);
      return queues;
    }
    return EnumSet.noneOf(Message.Queue.class);
  }

  private boolean matchApplies(Message.Match match, Message message) {

    if (!match.getApplicableClasses().isEmpty()) {
      if (!match.getApplicableClasses().contains(message.getMessageClass())) {
        return false;
      }
    }
    if (!match.getApplicableTypes().isEmpty()) {
      if (!match.getApplicableTypes().contains(message.getMessageType())) {
        return false;
      }
    }

    if (match.getMessagePredicate() != null) {
      if (!match.getMessagePredicate().test(message)) {
        return false;
      }
    }

    if (match.getPayloadMatch() != null) {
      if (!match.getPayloadMatch().equals(message.getPayload(Object.class))) {
        return false;
      }
    }

    return true;
  }

  @Override
  public boolean hasMessaging() {
    return this.amqpChannel != null;
  }

  @Override
  public boolean isConnected() {
    return this.amqpChannel != null && this.amqpChannel.isOnline();
  }

  @Override
  public boolean isSender() {
    return sender;
  }

  @Override
  public boolean isReceiver() {
    return receiver;
  }
}
