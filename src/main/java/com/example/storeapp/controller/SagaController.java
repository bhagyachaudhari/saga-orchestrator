package com.example.storeapp.controller;

import com.example.storeapp.dto.InventoryResponse;
import com.example.storeapp.dto.PaymentResponse;
import com.example.storeapp.model.Order;
import com.example.storeapp.repository.OrderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.util.Map;

@RestController
@RequestMapping("/sagas")
@RequiredArgsConstructor
public class SagaController {
    private final WebClient webClient;
    private final OrderRepository orderRepo; // optional if orchestrator updates order; otherwise orchestrator calls OrderService

    @PostMapping("/start")
    public Mono<ResponseEntity<String>> startSaga(@RequestBody Map<String,Object> req){
        Long orderId = Long.valueOf(req.get("orderId").toString());
        // For demo, fetch order info from OrderService
        return webClient.get().uri("http://localhost:8081/orders/{id}", orderId)
                .retrieve().bodyToMono(Order.class)
                .flatMap(order -> {
                    // 1. Payment
                    return webClient.post().uri("http://localhost:8082/pay")
                            .bodyValue(Map.of("orderId", order.getId(), "amount", order.getAmount()))
                            .retrieve().bodyToMono(PaymentResponse.class)
                            .flatMap(payResp -> {
                                if(!payResp.isSuccess()){
                                    // update order status via OrderService
                                    return failOrder(orderId, "PAYMENT_FAILED");
                                }
                                // 2. Reserve inventory
                                return webClient.post().uri("http://localhost:8083/reserve")
                                        .bodyValue(Map.of("orderId", order.getId(), "productId", order.getProductId(), "qty", order.getQty()))
                                        .retrieve().bodyToMono(InventoryResponse.class)
                                        .flatMap(invResp -> {
                                            if(!invResp.isSuccess()){
                                                // compensate payment
                                                return webClient.post().uri("http://localhost:8082/refund")
                                                        .bodyValue(Map.of("orderId", order.getId(), "txId", payResp.getTxId()))
                                                        .retrieve().bodyToMono(Void.class)
                                                        .then(failOrder(orderId, "INVENTORY_FAILED"));
                                            }
                                            // success: mark order completed
                                            return completeOrder(orderId);
                                        });
                            });
                })
                .map(r -> ResponseEntity.ok("Saga finished"))
                .onErrorResume(ex -> Mono.just(ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(ex.getMessage())));
    }

    private Mono<Void> completeOrder(Long orderId){
        return webClient.post().uri("http://localhost:8081/orders/{id}/status", orderId)
                .bodyValue(Map.of("status","COMPLETED"))
                .retrieve().bodyToMono(Void.class);
    }
    private Mono<Void> failOrder(Long orderId, String status){
        return webClient.post().uri("http://localhost:8081/orders/{id}/status", orderId)
                .bodyValue(Map.of("status","FAILED"))
                .retrieve().bodyToMono(Void.class);
    }
}

