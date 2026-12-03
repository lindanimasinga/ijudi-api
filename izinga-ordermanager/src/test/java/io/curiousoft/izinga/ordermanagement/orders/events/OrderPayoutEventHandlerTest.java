package io.curiousoft.izinga.ordermanagement.orders.events;

import io.curiousoft.izinga.commons.model.Basket;
import io.curiousoft.izinga.commons.model.DeviceType;
import io.curiousoft.izinga.commons.model.Order;
import io.curiousoft.izinga.commons.model.OrderStage;
import io.curiousoft.izinga.commons.model.ShippingData;
import io.curiousoft.izinga.commons.order.OrderRepository;
import io.curiousoft.izinga.commons.payout.events.OrderPayoutEvent;
import io.curiousoft.izinga.commons.payout.events.PayoutBalanceUpdatedEvent;
import io.curiousoft.izinga.recon.ReconService;
import io.curiousoft.izinga.recon.payout.PayoutBundle;
import io.curiousoft.izinga.recon.payout.PayoutType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * BUG-003 — OrderPayoutEventHandler wallet balance push fix.
 *
 * The original filter compared payout.getToId() against order.getId() (the ORDER id).
 * Since Payout.toId holds a USER/MESSENGER id, the filter never matched and
 * PayoutBalanceUpdatedEvent was never fired.
 *
 * Tests:
 *   (1) Match found — PayoutBalanceUpdatedEvent published for ANDROID and APPLE.
 *   (2) No match in payout bundle — no event published, no exception.
 *   (3) order.getShippingData() is null — no event published, no exception.
 *   (4) order.getShippingData().getMessengerId() is null — no event published, no exception.
 */
@ExtendWith(MockitoExtension.class)
class OrderPayoutEventHandlerTest {

    @Mock private OrderRepository orderRepository;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private ReconService reconService;

    private OrderPayoutEventHandler handler;

    @BeforeEach
    void setUp() {
        handler = new OrderPayoutEventHandler(orderRepository, eventPublisher, reconService);
    }

    // ---- (1) Match found — event published for ANDROID and APPLE ---------------

    @Test
    void handleNewOrderEvent_messengerIdMatchesPayout_publishesTwoBalanceEvents() {
        String orderId = "order-001";
        String messengerId = "messenger-001";

        Order order = makeOrder(orderId, messengerId);
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));

        io.curiousoft.izinga.recon.payout.Payout payout = makePayout(messengerId, BigDecimal.valueOf(75.00));
        PayoutBundle bundle = new PayoutBundle(PayoutType.MESSENGER, List.of(payout), "system");
        when(reconService.getCurrentPayoutBundleForMessenger()).thenReturn(bundle);

        OrderPayoutEvent event = new OrderPayoutEvent(this, orderId, true, true);
        handler.handleNewOrderEvent(event);

        ArgumentCaptor<PayoutBalanceUpdatedEvent> captor = ArgumentCaptor.forClass(PayoutBalanceUpdatedEvent.class);
        verify(eventPublisher, times(2)).publishEvent(captor.capture());

        List<PayoutBalanceUpdatedEvent> events = captor.getAllValues();
        boolean hasAndroid = events.stream().anyMatch(e -> e.getDeviceType() == DeviceType.ANDROID);
        boolean hasApple  = events.stream().anyMatch(e -> e.getDeviceType() == DeviceType.APPLE);
        assertTrue(hasAndroid, "Expected ANDROID balance event");
        assertTrue(hasApple,   "Expected APPLE balance event");

        events.forEach(e -> {
            assertEquals(messengerId, e.getUserId());
            assertEquals(0, BigDecimal.valueOf(75.00).compareTo(e.getBalance()));
        });

        // Order fields updated — Kotlin var shopPaid/messengerPaid generates getShopPaid()/getMessengerPaid()
        assertTrue(order.getShopPaid());
        assertTrue(order.getMessengerPaid());
        verify(orderRepository).save(order);
    }

    // ---- (2) No matching payout — no event, no exception -----------------------

    @Test
    void handleNewOrderEvent_noMatchingPayout_noEventPublished() {
        String orderId = "order-002";
        String messengerId = "messenger-002";

        Order order = makeOrder(orderId, messengerId);
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));

        // Bundle contains a payout for a DIFFERENT messenger — must not match
        io.curiousoft.izinga.recon.payout.Payout otherPayout = makePayout("other-messenger", BigDecimal.valueOf(50.00));
        PayoutBundle bundle = new PayoutBundle(PayoutType.MESSENGER, List.of(otherPayout), "system");
        when(reconService.getCurrentPayoutBundleForMessenger()).thenReturn(bundle);

        OrderPayoutEvent event = new OrderPayoutEvent(this, orderId, false, true);

        assertDoesNotThrow(() -> handler.handleNewOrderEvent(event));
        verify(eventPublisher, never()).publishEvent(any());
        verify(orderRepository).save(order);
    }

    // ---- (3) null shippingData — no event, no exception ------------------------

    @Test
    void handleNewOrderEvent_nullShippingData_noEventPublished() {
        String orderId = "order-003";

        Order order = makeOrderNoShipping(orderId);
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));

        // reconService should NOT be called — guard fires before the stream
        OrderPayoutEvent event = new OrderPayoutEvent(this, orderId, false, false);

        assertDoesNotThrow(() -> handler.handleNewOrderEvent(event));
        verify(reconService, never()).getCurrentPayoutBundleForMessenger();
        verify(eventPublisher, never()).publishEvent(any());
    }

    // ---- (4) null messengerId — no event, no exception -------------------------

    @Test
    void handleNewOrderEvent_nullMessengerId_noEventPublished() {
        String orderId = "order-004";

        Order order = makeOrder(orderId, null); // messengerId == null
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));

        OrderPayoutEvent event = new OrderPayoutEvent(this, orderId, false, false);

        assertDoesNotThrow(() -> handler.handleNewOrderEvent(event));
        verify(reconService, never()).getCurrentPayoutBundleForMessenger();
        verify(eventPublisher, never()).publishEvent(any());
    }

    // ---- Helpers ----------------------------------------------------------------

    private Order makeOrder(String orderId, String messengerId) {
        ShippingData shippingData = new ShippingData();
        shippingData.setMessengerId(messengerId);
        shippingData.setDeliveryFee(50.0);
        shippingData.setType(ShippingData.ShippingType.DELIVERY);
        Order order = new Order();
        order.setId(orderId);
        order.setShopId("shop-001");
        order.setShippingData(shippingData);
        order.setBasket(new Basket());
        order.setStage(OrderStage.STAGE_7_ALL_PAID);
        order.addStatusHistory(OrderStage.STAGE_7_ALL_PAID);
        return order;
    }

    private Order makeOrderNoShipping(String orderId) {
        Order order = new Order();
        order.setId(orderId);
        order.setShopId("shop-001");
        order.setBasket(new Basket());
        order.setStage(OrderStage.STAGE_7_ALL_PAID);
        order.addStatusHistory(OrderStage.STAGE_7_ALL_PAID);
        // shippingData intentionally left null
        return order;
    }

    /**
     * Builds a minimal Payout stub using Mockito since Payout is an abstract class
     * and its concrete subclass (MessengerPayout) has a complex constructor.
     */
    private io.curiousoft.izinga.recon.payout.Payout makePayout(String toId, BigDecimal total) {
        io.curiousoft.izinga.recon.payout.Payout payout = mock(io.curiousoft.izinga.recon.payout.Payout.class);
        when(payout.getToId()).thenReturn(toId);
        when(payout.getTotal()).thenReturn(total);
        return payout;
    }
}
