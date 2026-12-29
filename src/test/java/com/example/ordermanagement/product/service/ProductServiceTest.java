package com.example.ordermanagement.product.service;

import com.example.ordermanagement.common.exception.ResourceNotFoundException;
import com.example.ordermanagement.common.response.PageResponse;
import com.example.ordermanagement.product.dto.CreateProductRequest;
import com.example.ordermanagement.product.dto.ProductResponse;
import com.example.ordermanagement.product.dto.UpdateProductRequest;
import com.example.ordermanagement.product.dto.UpdateStockRequest;
import com.example.ordermanagement.product.entity.Product;
import com.example.ordermanagement.product.repository.ProductRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ProductServiceTest {

    @Mock
    private ProductRepository productRepository;
    @Mock
    private ProductCacheService productCacheService;

    private ProductService createService() {
        TransactionTemplate txTemplate = new TransactionTemplate() {
            @Override
            public <T> T execute(TransactionCallback<T> action) {
                return action.doInTransaction(mock(TransactionStatus.class));
            }
        };
        return new ProductService(productRepository, productCacheService, txTemplate);
    }

    @Test
    void createPersistsTrimmedProduct() {
        ProductService productService = createService();
        CreateProductRequest request = new CreateProductRequest("  Keyboard  ", "Mechanical", new BigDecimal("99.99"), 15);
        when(productRepository.save(any(Product.class))).thenAnswer(inv -> inv.getArgument(0));

        ProductResponse response = productService.create(request);

        assertThat(response.id()).isNotNull();
        assertThat(response.name()).isEqualTo("Keyboard");
        assertThat(response.price()).isEqualByComparingTo("99.99");
        assertThat(response.availableStock()).isEqualTo(15);
        verify(productRepository).save(any(Product.class));
    }

    @Test
    void getByIdThrowsWhenNotFound() {
        ProductService productService = createService();
        UUID id = UUID.randomUUID();
        when(productCacheService.get(id)).thenReturn(Optional.empty());
        when(productRepository.findById(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> productService.getById(id))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining(id.toString());
    }

    @Test
    void listReturnsPaginatedProducts() {
        ProductService productService = createService();
        Product product = new Product("Mouse", "Wireless", new BigDecimal("49.50"), 20);
        PageRequest pageable = PageRequest.of(0, 10);
        when(productRepository.findAll(pageable)).thenReturn(new PageImpl<>(List.of(product), pageable, 1));

        PageResponse<ProductResponse> response = productService.list(pageable);

        assertThat(response.content()).hasSize(1);
        assertThat(response.totalElements()).isEqualTo(1);
        assertThat(response.content().getFirst().name()).isEqualTo("Mouse");
    }

    @Test
    void updateModifiesProductDetails() {
        ProductService productService = createService();
        Product product = new Product("Old", "Old desc", new BigDecimal("10.00"), 5);
        when(productRepository.findById(product.getId())).thenReturn(Optional.of(product));
        when(productRepository.save(any(Product.class))).thenAnswer(inv -> inv.getArgument(0));

        ProductResponse response = productService.update(
                product.getId(),
                new UpdateProductRequest("New", "New desc", new BigDecimal("19.99"))
        );

        assertThat(response.name()).isEqualTo("New");
        assertThat(response.description()).isEqualTo("New desc");
        assertThat(response.price()).isEqualByComparingTo("19.99");
        assertThat(response.availableStock()).isEqualTo(5);
        verify(productCacheService).evict(product.getId());
    }

    @Test
    void updateStockRejectsNegativeStock() {
        ProductService productService = createService();
        Product product = new Product("Monitor", "4K", new BigDecimal("399.00"), 10);
        when(productRepository.findById(product.getId())).thenReturn(Optional.of(product));

        assertThatThrownBy(() -> productService.updateStock(product.getId(), new UpdateStockRequest(-1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("negative");
    }
}
