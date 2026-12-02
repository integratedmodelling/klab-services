package org.integratedmodelling.common.authentication.scope;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.integratedmodelling.klab.api.identities.Federation;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.SessionScope;
import org.junit.jupiter.api.Test;

class AMQPChannelTest {

  @Test
  void failedBrokerSetupReleasesThePartiallyOpenedConnection() throws Exception {
    var connection = mock(com.rabbitmq.client.Connection.class);
    var channel = mock(com.rabbitmq.client.Channel.class);
    when(connection.createChannel()).thenReturn(channel);
    doThrow(new java.io.IOException("exchange declaration failed")).when(channel)
        .exchangeDeclare(eq("federation"), eq(com.rabbitmq.client.BuiltinExchangeType.FANOUT),
            eq(true), eq(false), isNull());
    try (var factories = mockConstruction(com.rabbitmq.client.ConnectionFactory.class,
        (factory, context) -> when(factory.newConnection()).thenReturn(connection))) {
      var transport = new AMQPChannel(new Federation("federation", "amqp://broker"),
          "federation", mock(org.integratedmodelling.klab.api.services.runtime.Channel.class), null);
      assertFalse(transport.isOnline());
      verify(channel).close();
      verify(connection).close();
    }
  }

  @Test
  void disconnectPreservesExchangeAndClosesConnectionAfterQueueFailure() throws Exception {
    var context = mock(ContextScope.class);
    var twin = mock(org.integratedmodelling.klab.api.digitaltwin.DigitalTwin.class);
    when(context.getDigitalTwin()).thenReturn(twin);
    var transport = new AMQPChannel(new Federation("test", "amqp://broker"), null, context, null);
    var channel = mock(com.rabbitmq.client.Channel.class);
    var connection = mock(com.rabbitmq.client.Connection.class);
    setField(transport, "amqpChannel", channel);
    setField(transport, "connection", connection);
    setField(transport, "consumerQueue", "queue");
    setField(transport, "online", true);
    doThrow(new java.io.IOException("gone")).when(channel).queueDelete("queue");
    transport.disconnect();
    verify(channel).close();
    verify(connection).close();
    verify(channel, never()).exchangeDelete(any());
    assertFalse(transport.isOnline());
    transport.disconnect();
    verify(connection, times(1)).close();
  }

  @Test
  void fanoutEchoesAreDroppedAndOnlyPrivateWakeupsReturnToTheirOwnChannel() throws Exception {
    var connection = mock(com.rabbitmq.client.Connection.class);
    var broker = mock(com.rabbitmq.client.Channel.class);
    when(connection.createChannel()).thenReturn(broker);
    var queue = mock(com.rabbitmq.client.AMQP.Queue.DeclareOk.class);
    when(queue.getQueue()).thenReturn("private.receiver");
    when(broker.queueDeclare()).thenReturn(queue);
    var received = new java.util.ArrayList<org.integratedmodelling.klab.api.services.runtime.Message>();
    try (var factories = mockConstruction(com.rabbitmq.client.ConnectionFactory.class,
        (factory, construction) -> when(factory.newConnection()).thenReturn(connection))) {
      var channel = AMQPChannel.forAgent(new Federation("test", "amqp://broker"), "urn:actor",
          mock(org.integratedmodelling.klab.api.services.runtime.Channel.class), received::add);
      var callback = org.mockito.ArgumentCaptor.forClass(com.rabbitmq.client.DeliverCallback.class);
      verify(broker).basicConsume(eq("private.receiver"), eq(true), callback.capture(),
          any(com.rabbitmq.client.CancelCallback.class));
      var ask = message("PING", "one");
      var wake = message(org.integratedmodelling.klab.api.actors.RuntimeAgent.CONTEXT_EVENT_DELIVERY, "ticket");
      channel.post(ask);
      assertFalse(channel.postContextWakeup(ask));
      assertTrue(channel.postContextWakeup(wake));
      var properties = org.mockito.ArgumentCaptor.forClass(com.rabbitmq.client.AMQP.BasicProperties.class);
      verify(broker).basicPublish(eq(""), eq("private.receiver"), properties.capture(), any(byte[].class));
      var origin = properties.getValue();
      assertTrue(origin.getHeaders().containsKey("channelId"));
      var remote = origin.builder().headers(java.util.Map.of("channelId", "remote")).build();
      var listener = callback.getValue();
      deliver(listener, "fanout", "", origin, ask);
      deliver(listener, "fanout", "", remote, wake);
      deliver(listener, "", "private.receiver", remote, wake);
      deliver(listener, "", "private.receiver", origin, ask);
      assertTrue(received.isEmpty());
      deliver(listener, "fanout", "", remote, ask);
      deliver(listener, "", "private.receiver", origin, wake);
      assertEquals(2, received.size());
      channel.disconnect();
    }
  }

  private static org.integratedmodelling.klab.api.services.runtime.Message message(String type, String payload) {
    return org.integratedmodelling.klab.api.services.runtime.Message.create("urn:actor",
        org.integratedmodelling.klab.api.services.runtime.Message.MessageClass.AgentCommunication,
        org.integratedmodelling.klab.api.services.runtime.Message.MessageType.CustomAgentMessage,
        new org.integratedmodelling.klab.api.actors.RuntimeAgent.CustomMessage(
            org.integratedmodelling.klab.api.collections.Constant.create(type),payload));
  }

  private static void deliver(com.rabbitmq.client.DeliverCallback listener, String exchange, String key,
      com.rabbitmq.client.AMQP.BasicProperties props, org.integratedmodelling.klab.api.services.runtime.Message message)
      throws Exception {
    listener.handle("consumer", new com.rabbitmq.client.Delivery(
        new com.rabbitmq.client.Envelope(1,false,exchange,key), props,
        org.integratedmodelling.common.utils.Utils.Json.asString(message).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
  }

  private void setField(Object target, String name, Object value) throws Exception {
    var field = AMQPChannel.class.getDeclaredField(name);
    field.setAccessible(true);
    field.set(target, value);
  }

  @Test
  void agentExchangeNamesAreStableBoundedAndFederationQualified() {
    var firstFederation = new Federation("first", "amqp://broker");
    var secondFederation = new Federation("second", "amqp://broker");
    String urn = "user:agent:runtime-incarnation:1";

    String first = AMQPChannel.agentExchangeId(firstFederation, urn);
    String repeated = AMQPChannel.agentExchangeId(firstFederation, urn);
    String second = AMQPChannel.agentExchangeId(secondFederation, urn);

    assertEquals(first, repeated);
    assertNotEquals(first, second);
    assertTrue(first.startsWith("klab.agent."));
    assertTrue(first.length() < 256);
  }

  @Test
  void explicitlyInstrumentedSessionsAndContextsUseTheirOwnExchange() {
    var federation = new Federation("local", "amqp://broker");

    assertEquals(
        "session-1",
        MessagingChannelImpl.scopeExchangeId(mock(SessionScope.class), federation, "session-1"));
    assertEquals(
        "context-1",
        MessagingChannelImpl.scopeExchangeId(mock(ContextScope.class), federation, "context-1"));
    assertEquals(
        "local", MessagingChannelImpl.scopeExchangeId(new Object(), federation, "ignored"));
  }
}
