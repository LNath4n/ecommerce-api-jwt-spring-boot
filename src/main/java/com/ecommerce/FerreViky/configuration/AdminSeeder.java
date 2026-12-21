package com.ecommerce.FerreViky.configuration;

import com.ecommerce.FerreViky.models.Cart;
import com.ecommerce.FerreViky.models.Customer;
import com.ecommerce.FerreViky.models.Customer.Role;
import com.ecommerce.FerreViky.models.Product;
import com.ecommerce.FerreViky.models.Product.ProductType;
import com.ecommerce.FerreViky.models.VirtualCode;
import com.ecommerce.FerreViky.repository.CartRepository;
import com.ecommerce.FerreViky.repository.CustomerRepository;
import com.ecommerce.FerreViky.repository.ProductRepository;
import com.ecommerce.FerreViky.repository.VirtualCodeRepository;
import com.ecommerce.FerreViky.utils.CodeHasher;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;

@Component
@Profile("dev")
@RequiredArgsConstructor
public class AdminSeeder implements CommandLineRunner {

    private final CustomerRepository customerRepository;
    private final ProductRepository productRepository;
    private final VirtualCodeRepository virtualCodeRepository;
    private final PasswordEncoder passwordEncoder;
    private final CodeHasher codeHasher;
    private final CartRepository cartRepository;
    private static final String QA_CLIENT_PASSWORD = "Qa!client123";

    @Override
    public void run(String... args) {
        String email = "admin@admin.com";
        seedQaClients();

        if (!customerRepository.existsByEmail(email)) {
            customerRepository.save(Customer.builder()
                    .email(email)
                    .password(passwordEncoder.encode("1234567890"))
                    .role(Role.ADMIN)
                    .name("Admin")
                    .emailVerified(true)
                    .build());
        }

        seedProducts();
    }

    private void seedProducts() {
        seedProduct(
                "DEMO-PRODUCT-001",
                "Producto de prueba",
                "producto-de-prueba",
                "Producto de ejemplo para probar compras y códigos.",
                "Demo",
                "49.99",
                "25.00",
                "Ve a Steam");

        seedProduct(
                "DEMO-PRODUCT-002",
                "Antivirus de prueba",
                "antivirus-de-prueba",
                "Licencia de antivirus de ejemplo por 1 año.",
                "Windows",
                "199.99",
                "120.00",
                "Abre el antivirus e ingresa el código en la sección de activación.");

        seedProduct(
                "DEMO-PRODUCT-003",
                "Suite de oficina de prueba",
                "suite-de-oficina-de-prueba",
                "Licencia de ejemplo para una suite de oficina.",
                "Windows",
                "499.99",
                "320.00",
                "Inicia sesión en tu cuenta y canjea el código.");

        seedProduct(
                "DEMO-PRODUCT-004",
                "Editor de video de prueba",
                "editor-de-video-de-prueba",
                "Licencia de ejemplo para un editor de video.",
                "Mac",
                "349.99",
                "210.00",
                "Abre el editor y pega el código en el menú de licencia.");
    }

    private void seedProduct(String sku,
                             String name,
                             String slug,
                             String description,
                             String platform,
                             String salePrice,
                             String costPrice,
                             String redemptionInstructions) {
        Product product = productRepository.findBySku(sku)
                .orElseGet(() -> {
                    Product demoProduct = new Product();
                    demoProduct.setSku(sku);
                    demoProduct.setName(name);
                    demoProduct.setSlug(slug);
                    demoProduct.setDescription(description);
                    demoProduct.setPlatform(platform);
                    demoProduct.setType(ProductType.SOFTWARE);
                    demoProduct.setRegion("GLOBAL");
                    demoProduct.setCurrency("MXN");
                    demoProduct.setSalePrice(new BigDecimal(salePrice));
                    demoProduct.setCostPrice(new BigDecimal(costPrice));
                    demoProduct.setRedemptionInstructions(redemptionInstructions);
                    demoProduct.setActive(true);
                    return productRepository.save(demoProduct);
                });

        seedCodes(product, sku);
    }

    private void seedCodes(Product product, String sku) {
        // DEMO-PRODUCT-001 -> DEMO-PRODUCT-CODE-001 (se conservan los códigos originales)
        String prefix = sku.equals("DEMO-PRODUCT-001")
                ? "DEMO-PRODUCT-CODE-"
                : sku + "-CODE-";

        // Cantidades fijas para que el seeder sea reproducible (entre 1 y 5)
        int codeCount = switch (sku) {
            case "DEMO-PRODUCT-001" -> 1;
            case "DEMO-PRODUCT-002" -> 4;
            case "DEMO-PRODUCT-003" -> 2;
            case "DEMO-PRODUCT-004" -> 5;
            default -> 1;
        };

        // hash -> code
        Map<String, String> codesByHash = new LinkedHashMap<>();
        for (int i = 1; i <= codeCount; i++) {
            String code = prefix + String.format("%03d", i);
            codesByHash.putIfAbsent(codeHasher.hash(code), code);
        }

        Set<String> existingHashes = new HashSet<>(
                virtualCodeRepository.findExistingHashes(codesByHash.keySet()));

        List<VirtualCode> codesToSave = codesByHash.entrySet().stream()
                .filter(entry -> !existingHashes.contains(entry.getKey()))
                .map(entry -> {
                    VirtualCode virtualCode = new VirtualCode();
                    virtualCode.setProduct(product);
                    virtualCode.setCode(entry.getValue());
                    virtualCode.setCodeHash(entry.getKey());
                    return virtualCode;
                })
                .toList();

        if (!codesToSave.isEmpty()) {
            virtualCodeRepository.saveAll(codesToSave);
        }
    }

    private void seedQaClients() {
        for (int i = 1; i <= 3; i++) {
            String clientEmail = "qa.client" + i + "@example.com";
            if (customerRepository.existsByEmail(clientEmail)) continue;

            Customer client = customerRepository.save(Customer.builder()
                    .email(clientEmail)
                    .password(passwordEncoder.encode(QA_CLIENT_PASSWORD))
                    .role(Role.USER)
                    .name(switch (i) {
                        case 1 -> "Cliente QA Uno";
                        case 2 -> "Cliente QA Dos";
                        case 3 -> "Cliente QA Tres";
                        default -> "Cliente QA";
                    })
                    .phone(switch (i) {
                        case 1 -> "5512345601";
                        case 2 -> "5512345602";
                        case 3 -> "5512345603";
                        default -> "5512345600";
                    })
                    .emailVerified(true)
                    .build());

            Cart cart = new Cart();
            cart.setCustomer(client);
            cart.setCreatedAt(LocalDateTime.now());
            cartRepository.save(cart);
        }
    }
}