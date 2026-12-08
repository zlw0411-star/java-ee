package com.restaurant.order;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class OrderStateMachineAndFallbackTest {
    private TokenUtil tokens;
    private UserClient userClient;
    private DiningTableRepository tables;
    private DishRepository dishes;
    private DishCategoryRepository categories;
    private RestaurantOrderRepository orders;
    private OrderItemRepository items;
    private OrderController controller;
    private DiningTable table;

    @BeforeEach
    void setUp() {
        tokens = new TokenUtil("test-secret", 720);
        userClient = mock(UserClient.class);
        tables = mock(DiningTableRepository.class);
        dishes = mock(DishRepository.class);
        categories = mock(DishCategoryRepository.class);
        orders = mock(RestaurantOrderRepository.class);
        items = mock(OrderItemRepository.class);
        controller = new OrderController(tokens, userClient, tables, dishes, categories, orders, items);

        table = new DiningTable();
        table.id = 5L;
        table.tableNo = "T5";
        table.tableCode = "code5";
        when(tables.lockById(5L)).thenReturn(Optional.of(table));
        when(orders.findFirstByTableIdAndStatusIn(eq(5L), any())).thenReturn(Optional.empty());
        when(orders.countByOrderNoStartingWith(any())).thenReturn(0L);
        when(orders.save(any(RestaurantOrder.class))).thenAnswer(call -> call.getArgument(0));
    }

    @Test
    void fallsBackToFullPriceWhenUserServiceFails() {
        when(userClient.discount(101L)).thenThrow(new RuntimeException("user-service unavailable"));
        String token = "Bearer " + tokens.issue(101L, "user101", "CUSTOMER");

        ResponseEntity<?> response = controller.create(token,
                new OrderController.CreateOrderRequest(5L, OrderMode.CUSTOMER, 101L, 101L, "code5", null));

        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        RestaurantOrder created = (RestaurantOrder) response.getBody();
        assertNotNull(created);
        assertEquals(BigDecimal.ONE, created.discountRate);
        assertEquals(TableStatus.OCCUPIED, table.getStatus());
    }

    @Test
    void rejectsSubmitWithNoItemsAndRejectsSettleOnDraft() {
        RestaurantOrder draftEmpty = new RestaurantOrder();
        draftEmpty.setCustomerId(101L);
        draftEmpty.setStatus(OrderStatus.DRAFT);
        draftEmpty.setTable(table);
        when(orders.findById(88L)).thenReturn(Optional.of(draftEmpty));

        String customerToken = "Bearer " + tokens.issue(101L, "user101", "CUSTOMER");
        String waiterToken = "Bearer " + tokens.issue(201L, "waiter", "WAITER");

        assertEquals(HttpStatus.BAD_REQUEST, controller.submit(customerToken, 88L).getStatusCode());
        assertEquals(OrderStatus.DRAFT, draftEmpty.getStatus());

        assertEquals(HttpStatus.BAD_REQUEST, controller.settle(waiterToken, 88L).getStatusCode());
        assertEquals(OrderStatus.DRAFT, draftEmpty.getStatus());
        verify(orders, never()).save(any(RestaurantOrder.class));
    }

    @Test
    void rejectsAddingItemsToSettledOrCancelledOrders() {
        Dish dish = new Dish();
        dish.id = 3L;
        dish.setPrice(new BigDecimal("48.00"));
        when(dishes.findById(3L)).thenReturn(Optional.of(dish));

        String waiterToken = "Bearer " + tokens.issue(201L, "waiter", "WAITER");
        for (OrderStatus terminal : new OrderStatus[]{OrderStatus.SETTLED, OrderStatus.CANCELLED}) {
            RestaurantOrder order = new RestaurantOrder();
            order.setStatus(terminal);
            when(orders.findById(90L)).thenReturn(Optional.of(order));

            ResponseEntity<?> res = controller.addItem(waiterToken, 90L, new OrderController.AddItemRequest(3L, 2));
            assertEquals(HttpStatus.BAD_REQUEST, res.getStatusCode());
        }
        verify(items, never()).save(any(OrderItem.class));
    }
}
