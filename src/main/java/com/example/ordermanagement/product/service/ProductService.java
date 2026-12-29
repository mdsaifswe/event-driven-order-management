package com.example.ordermanagement.product.service;

import com.example.ordermanagement.common.exception.ResourceNotFoundException;
import com.example.ordermanagement.common.response.PageResponse;
import com.example.ordermanagement.product.dto.CreateProductRequest;
import com.example.ordermanagement.product.dto.ProductResponse;
import com.example.ordermanagement.product.dto.UpdateProductRequest;
import com.example.ordermanagement.product.dto.UpdateStockRequest;
import com.example.ordermanagement.product.entity.Product;
import com.example.ordermanagement.product.repository.ProductRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

@Service
public class ProductService {

    private final ProductRepository productRepository;
    private final ProductCacheService productCacheService;
    private final TransactionTemplate transactionTemplate;

    public ProductService(
            ProductRepository productRepository,
            ProductCacheService productCacheService,
            TransactionTemplate transactionTemplate) {
        this.productRepository = productRepository;
        this.productCacheService = productCacheService;
        this.transactionTemplate = transactionTemplate;
    }

    @Transactional
    public ProductResponse create(CreateProductRequest request) {
        Product product = new Product(
                request.name().trim(),
                request.description(),
                request.price(),
                request.availableStock()
        );
        return ProductResponse.from(productRepository.save(product));
    }

    public ProductResponse getById(UUID id) {
        return productCacheService.get(id).orElseGet(() -> {
            ProductResponse fromDb = transactionTemplate.execute(
                    status -> ProductResponse.from(findProductOrThrow(id))
            );
            if (fromDb != null) {
                productCacheService.put(fromDb);
            }
            return fromDb;
        });
    }

    @Transactional(readOnly = true)
    public PageResponse<ProductResponse> list(Pageable pageable) {
        Page<ProductResponse> page = productRepository.findAll(pageable).map(ProductResponse::from);
        return PageResponse.from(page);
    }

    public ProductResponse update(UUID id, UpdateProductRequest request) {
        ProductResponse updated = transactionTemplate.execute(status -> {
            Product product = findProductOrThrow(id);
            product.updateDetails(request.name().trim(), request.description(), request.price());
            return ProductResponse.from(productRepository.save(product));
        });
        productCacheService.evict(id);
        return updated;
    }

    public ProductResponse updateStock(UUID id, UpdateStockRequest request) {
        ProductResponse updated = transactionTemplate.execute(status -> {
            Product product = findProductOrThrow(id);
            product.updateAvailableStock(request.availableStock());
            return ProductResponse.from(productRepository.save(product));
        });
        productCacheService.evict(id);
        return updated;
    }

    private Product findProductOrThrow(UUID id) {
        return productRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + id));
    }
}
