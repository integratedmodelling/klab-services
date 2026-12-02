package org.integratedmodelling.common.authentication.scope;

import com.rabbitmq.client.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.Klab;
import org.integratedmodelling.klab.api.actors.RuntimeAgent;
import org.integratedmodelling.klab.api.identities.Federation;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.scope.SessionScope;
import org.integratedmodelling.klab.api.services.runtime.Message;

/**
 * A channel that connects to an AMQP broker and provides methods to send and receive messages. This
 * class is used for communication between instances of the same class with the same brokerUri and
 * queue. Uses a fanout exchange to implement a publish-subscribe pattern where all subscribers
 * receive all messages.
 *
 * <p>Re: persistence, the strategy is:
 *
 * <p>1. Each federation creates a persistent and a temporary exchange, except the LOCAL_FEDERATION
 * on the local broker, which only creates a temporary exchange.
 *
 * <p>2. Each session scope is a channel to the default federation's exchange - persistent for
 * non-local brokers, temporary otherwise.
 *
 * <p>3. Each context scope is a channel to an exchange whose persistence is linked to the digital
 * twin's configuration. If the latter is persistent, the exchange is also persistent.
 *
 * <p>Currently, there is one exchange per federation and all queues are created in it, which is
 * incompatible with these specs as the exchange and the queue's persistence must be consistent.
 * Must create an exchange per context scope. ALSO: check logic at close() - first, check if it's
 * called on delete action or close action. If delete, currently calling queueDelete
 * indiscriminately, which is wrong. If non-persistent, must close queue AND exchange. If
 * persistent, must close but not delete.
 */
public class AMQPChannel {

  private final String brokerUri;
  private final String exchangeId;
  private final org.integratedmodelling.klab.api.services.runtime.Channel klabChannel;
  private final Federation federation;
  private ConnectionFactory connectionFactory;
  private Connection connection;
  private Channel amqpChannel;
  private boolean connected = false;
  private final Consumer<Message> messageConsumer;
  private String consumerQueue;
  private AMQP.BasicProperties props;
  private boolean online = false;
  private String channelTag;
  private Collection<Message.Queue> queues;
  private final Boolean durableExchange;
  private final boolean autoDeleteExchange;
  private final boolean deleteExchangeOnClose;

  /**
   * Creates a new AMQPChannel with the specified federation and queue.
   *
   * @param federation the federation containing the broker URI
   * @param exchangeId the exchange name (scope ID for contexts, federation ID for user scopes. Null
   *     can be passed but will cause an inoperative channel)
   */
  public AMQPChannel(
      Federation federation,
      String exchangeId,
      org.integratedmodelling.klab.api.services.runtime.Channel channel,
      Consumer<Message> messageConsumer) {
    this(federation, exchangeId, channel, messageConsumer, null, false, false);
  }

  /**
   * Create a symmetric agent channel. Agent exchanges are transient and auto-delete after their
   * last bound consumer disappears. Unlike scope channels, either side can publish or consume.
   */
  public static AMQPChannel forAgent(
      Federation federation,
      String agentUrn,
      org.integratedmodelling.klab.api.services.runtime.Channel channel,
      Consumer<Message> messageConsumer) {
    return new AMQPChannel(
        federation,
        agentExchangeId(federation, agentUrn),
        channel,
        messageConsumer,
        false,
        true,
        false);
  }

  /**
   * Produce a bounded, federation-qualified exchange name without exposing raw scope identifiers
   * in the broker namespace.
   */
  static String agentExchangeId(Federation federation, String agentUrn) {
    String federationId = federation == null ? "" : String.valueOf(federation.getId());
    String endpoint = federationId + '\0' + String.valueOf(agentUrn);
    return "klab.agent."
        + UUID.nameUUIDFromBytes(endpoint.getBytes(StandardCharsets.UTF_8));
  }

  private AMQPChannel(
      Federation federation,
      String exchangeId,
      org.integratedmodelling.klab.api.services.runtime.Channel channel,
      Consumer<Message> messageConsumer,
      Boolean durableExchange,
      boolean autoDeleteExchange,
      boolean deleteExchangeOnClose) {

    this.brokerUri = federation.getBroker();
    this.exchangeId = exchangeId;
    this.federation = federation;
    this.messageConsumer = messageConsumer;
    this.klabChannel = channel;
    this.durableExchange = durableExchange;
    this.autoDeleteExchange = autoDeleteExchange;
    this.deleteExchangeOnClose = deleteExchangeOnClose;
    if (exchangeId == null || channel == null) {
      this.online = false;
      //      Utils.DebugFile.println(
      //          "NO CHANNEL FOR "
      //              + channel.getClass().getSimpleName()
      //              + " in "
      //              + Klab.INSTANCE.getExecutionContext());
    } else {
      this.online = connect();
      //      Utils.DebugFile.println(
      //          "NEW CHANNEL FOR "
      //              + channel.getClass().getSimpleName()
      //              + ": exchangeId="
      //              + exchangeId
      //              + " in "
      //              + Klab.INSTANCE.getExecutionContext());
    }
  }

  public Federation getFederation() {
    return federation;
  }

  public void filter(Collection<Message.Queue> queues) {
    this.queues = queues;
  }

  /**
   * Connects to the AMQP broker and creates a channel.
   *
   * @return true if the connection was successful, false otherwise
   */
  private boolean connect() {

    // initialize for the federation. If we are a context, refine later
    var persistence =
        durableExchange == null
            ? Federation.LOCAL_FEDERATION_ID.equals(federation.getId()) ? 1 : 2
            : durableExchange ? 2 : 1;

    try {
      // Create connection factory
      connectionFactory = new ConnectionFactory();
      connectionFactory.setUri(brokerUri);

      if (klabChannel instanceof ContextScope contextScope) {
        var configuration = contextScope.getConfiguration();
        if (configuration != null
            && persistence == 2
            && !configuration.getPersistence().persistent) {
          persistence = 1;
        }
      }

      // Create connection and channel
      connection = connectionFactory.newConnection();
      amqpChannel = connection.createChannel();
      channelTag = UUID.randomUUID().toString();
      this.props =
          new AMQP.BasicProperties.Builder()
              .headers(Map.of("channelId", channelTag))
              .deliveryMode(persistence) // persistent
              .contentType("text/plain")
              .build();

      // Declare a fanout exchange
      amqpChannel.exchangeDeclare(
          exchangeId, BuiltinExchangeType.FANOUT, persistence == 2, autoDeleteExchange, null);

      connected = true;

      if (messageConsumer != null) {
        // Create and bind a transient queue only for receivers. Sender-only channels do not need a
        // queue and no longer consume every publication only to discard it.
        consumerQueue = amqpChannel.queueDeclare().getQueue();
        amqpChannel.queueBind(consumerQueue, exchangeId, "");

        DeliverCallback deliverCallback =
            (consumerTag, delivery) -> {
              try {
                // RabbitMQ's default exchange routes a wakeup only to this exclusive queue.
                // All publications to the shared exchange keep ordinary origin suppression.
                var envelope = delivery.getEnvelope();
                boolean privateQueue = envelope.getExchange().isEmpty()
                    && consumerQueue.equals(envelope.getRoutingKey());
                var headers = delivery.getProperties() == null ? null : delivery.getProperties().getHeaders();
                boolean ownOrigin = headers != null && channelTag.equals(String.valueOf(headers.get("channelId")));
                if (privateQueue != ownOrigin) return;

                // Parse the message from JSON
                Message message =
                    Utils.Json.parseObject(
                        new String(delivery.getBody(), StandardCharsets.UTF_8), Message.class);

                if (privateQueue != isContextWakeup(message)) return;

                // Filter by subscribed queues if provided
                if (queues != null && !queues.isEmpty() && !queues.contains(message.getQueue())) {
                  return;
                }

                // Broadcast semantics within the same exchange: no dispatchId filtering here
                messageConsumer.accept(message);
              } catch (Exception e) {
                Logging.INSTANCE.error(
                    "Error processing received message: "
                        + e.getMessage()
                        + "\n"
                        + new String(delivery.getBody(), StandardCharsets.UTF_8)
                        + "\nqueue="
                        + consumerQueue);
              }
            };

        // Start consuming messages from the unique queue
        amqpChannel.basicConsume(consumerQueue, true, deliverCallback, consumerTag -> {});
      }

      return true;

    } catch (Exception e) {
      disconnect();
      Logging.INSTANCE.error(
          "Error connecting to AMQP broker: "
              + e.getMessage()
              + "\n"
              + brokerUri
              + "\nqueue="
              + consumerQueue);
      return false;
    }
  }

  /**
   * Send the message with its own queue filters.
   *
   * @param scope
   * @param message
   */
  public void send(Scope scope, Object... message) {
    post(Message.create(scope, message));
  }

  /**
   * Sends any message to the exchange.
   *
   * @param message the message to send
   */
  public void post(Message message) {
    if (!connected && !connect()) {
      Logging.INSTANCE.error("Cannot post message: not connected to broker");
      return;
    }
    publish(exchangeId, "", message);
  }

  private static boolean isContextWakeup(Message message) {
    if (message.getMessageClass() != Message.MessageClass.AgentCommunication
        || message.getMessageType() != Message.MessageType.CustomAgentMessage) return false;
    var custom = message.getPayload(RuntimeAgent.CustomMessage.class);
    return custom != null && custom.type() != null
        && RuntimeAgent.CONTEXT_EVENT_DELIVERY.equals(custom.type().getValue());
  }

  /** Send a durable-handler wakeup to this transport's exclusive consumer through the broker. */
  public boolean postContextWakeup(Message message) {
    return connected && consumerQueue != null && isContextWakeup(message)
        && publish("", consumerQueue, message);
  }

  private boolean publish(String exchange, String routingKey, Message message) {
    try {
      amqpChannel.basicPublish(exchange, routingKey, props,
          Utils.Json.asString(message).getBytes(StandardCharsets.UTF_8));
      return true;
    } catch (IOException e) {
      Logging.INSTANCE.error("Error posting AMQP message", e);
      return false;
    }
  }

  public boolean isOnline() {
    return online;
  }

  /** Closes the connection to the AMQP broker. */
  public void close() {
    close(true);
  }

  /** Release this peer's transport without deleting the shared exchange or remote twin. */
  public void disconnect() {
    close(false);
  }

  private synchronized void close(boolean removeExchange) {
    if (amqpChannel != null) {
      try {
        if (consumerQueue != null) {
          amqpChannel.queueDelete(consumerQueue);
        }
        if (removeExchange && (deleteExchangeOnClose
            || (!autoDeleteExchange
                && klabChannel instanceof ContextScope contextScope
                && contextScope.getDigitalTwin() != null
                && !contextScope.getDigitalTwin().isClient()))) {
          amqpChannel.exchangeDelete(exchangeId);
        }
      } catch (Exception e) {
        Logging.INSTANCE.error("Error closing channel: " + e.getMessage());
      } finally {
        try {
          amqpChannel.close();
        } catch (Exception e) {
          Logging.INSTANCE.error("Error closing AMQP channel: " + e.getMessage());
        }
        amqpChannel = null;
      }
    }

    if (connection != null) {
      try {
        connection.close();
      } catch (Exception e) {
        Logging.INSTANCE.error("Error closing connection: " + e.getMessage());
      } finally {
        connection = null;
      }
    }

    connected = false;
    online = false;
  }
}
