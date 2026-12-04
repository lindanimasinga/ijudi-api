package io.curiousoft.izinga.ordermanagement.orders.events;

import io.curiousoft.izinga.commons.order.OrderRepository;
import io.curiousoft.izinga.commons.payout.events.OrderPayoutEvent;
import io.curiousoft.izinga.commons.payout.events.PayoutBalanceUpdatedEvent;
import io.curiousoft.izinga.recon.ReconService;
import io.curiousoft.izinga.commons.model.DeviceType;
import lombok.extern.slf4j.Slf4j;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.math.RoundingMode;
import java.util.Objects;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class OrderPayoutEventHandler {

    private final OrderRepository orderRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final ReconService reconService;

    @EventListener
    public void handleNewOrderEvent(OrderPayoutEvent event) {
        log.info("Received payout for order {}", event.getOrderId());
        orderRepository.findById(event.getOrderId())
                .ifPresent(order -> {
                    order.setShopPaid(event.isStorePaid());
                    order.setMessengerPaid(event.isMessengerPaid());
                    orderRepository.save(order);

                    // BUG-003: the original filter compared payout.getToId() against
                    // order.getId() (the ORDER id).  Payout.toId holds a USER/MESSENGER id,
                    // so the filter could never match and PayoutBalanceUpdatedEvent was never
                    // fired.  Compare against the messenger id from ShippingData instead,
                    // matching the pattern already used in MessengerOrderEventHandler.
                    if (order.getShippingData() == null || order.getShippingData().getMessengerId() == null) {
                        log.warn("Order {} has no messenger id — skipping wallet balance update", order.getId());
                        return;
                    }
                    String messengerId = order.getShippingData().getMessengerId();

                    //get payout balance send event to update payout
                    reconService.getCurrentPayoutBundleForMessenger().getPayouts().stream()
                            .filter(payout -> payout.getToId().equals(messengerId))
                            .findFirst()
                            .ifPresent(payout -> {
                                var payoutTotal = payout.getTotal().setScale(2, RoundingMode.HALF_UP);
                                var balanceEventAndroid = new PayoutBalanceUpdatedEvent(messengerId,
                                        payoutTotal,
                                        DeviceType.ANDROID,
                                        this);
                                eventPublisher.publishEvent(balanceEventAndroid);
                                var balanceEventIOS = new PayoutBalanceUpdatedEvent(messengerId,
                                        payoutTotal,
                                        DeviceType.APPLE,
                                        this);
                                eventPublisher.publishEvent(balanceEventIOS);
                            });
                });
    }

}
