package com.ecommerce.FerreViky.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.ecommerce.FerreViky.dto.dtos.category.CategoryDTO.CategoryRequest;
import com.ecommerce.FerreViky.dto.dtos.product.ProductDTO.CategoryOptionResponse;
import com.ecommerce.FerreViky.exceptions.category.CategoryExceptions.CategoryHasProductsException;
import com.ecommerce.FerreViky.exceptions.category.CategoryExceptions.DuplicateCategoryException;
import com.ecommerce.FerreViky.exceptions.product.ProductExceptions.CategoryNotFoundException;
import com.ecommerce.FerreViky.models.Category;
import com.ecommerce.FerreViky.repository.CategoryRepository;
import com.ecommerce.FerreViky.repository.ProductRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.Optional;

@ExtendWith(MockitoExtension.class)
@DisplayName("CategoryService - Unit tests")
class CategoryServiceTest {

    @Mock
    private CategoryRepository categoryRepository;
    @Mock
    private ProductRepository productRepository;

    @InjectMocks
    private CategoryService categoryService;

    //  createCategory

    @Test
    @DisplayName("When creating a valid category, it is saved and returned with its id and name")
    void createCategory_valid_savesAndReturnsResponse() {
        // Arrange
        when(categoryRepository.existsByNameIgnoreCase("Herramientas")).thenReturn(false);
        when(categoryRepository.saveAndFlush(any(Category.class))).thenAnswer(inv -> {
            Category c = inv.getArgument(0);
            c.setId(1L);
            return c;
        });

        // Act
        CategoryOptionResponse result = categoryService.createCategory(new CategoryRequest("Herramientas"));

        // Assert
        assertEquals(1L, result.id());
        assertEquals("Herramientas", result.name());
    }

    @Test
    @DisplayName("When the name has extra spaces, it is trimmed before checking duplicates and before saving")
    void createCategory_trimsName() {
        // Arrange
        when(categoryRepository.existsByNameIgnoreCase("Herramientas")).thenReturn(false);
        when(categoryRepository.saveAndFlush(any(Category.class))).thenAnswer(inv -> inv.getArgument(0));

        // Act
        categoryService.createCategory(new CategoryRequest("   Herramientas   "));

        // Assert
        verify(categoryRepository).existsByNameIgnoreCase("Herramientas");
        ArgumentCaptor<Category> saved = ArgumentCaptor.forClass(Category.class);
        verify(categoryRepository).saveAndFlush(saved.capture());
        assertEquals("Herramientas", saved.getValue().getName());
    }

    @Test
    @DisplayName("When a category with that name already exists, it throws DuplicateCategoryException and does not save")
    void createCategory_duplicateName_throwsDuplicate() {
        // Arrange
        when(categoryRepository.existsByNameIgnoreCase("Herramientas")).thenReturn(true);

        // Act + Assert
        assertThrows(DuplicateCategoryException.class,
                () -> categoryService.createCategory(new CategoryRequest("Herramientas")));
        verify(categoryRepository, never()).saveAndFlush(any());
    }

    @Test
    @DisplayName("When the database rejects the name (concurrent request), it throws DuplicateCategoryException")
    void createCategory_constraintViolation_throwsDuplicate() {
        // Arrange (la revisión pasó, pero otra petición ganó la carrera)
        when(categoryRepository.existsByNameIgnoreCase("Herramientas")).thenReturn(false);
        when(categoryRepository.saveAndFlush(any(Category.class)))
                .thenThrow(new DataIntegrityViolationException("Duplicate entry"));

        // Act + Assert
        assertThrows(DuplicateCategoryException.class,
                () -> categoryService.createCategory(new CategoryRequest("Herramientas")));
    }

    //  updateCategory

    @Test
    @DisplayName("When updating a category that does not exist, it throws CategoryNotFoundException")
    void updateCategory_notFound_throwsCategoryNotFound() {
        // Arrange
        when(categoryRepository.findById(1L)).thenReturn(Optional.empty());

        // Act + Assert
        assertThrows(CategoryNotFoundException.class,
                () -> categoryService.updateCategory(1L, new CategoryRequest("Plomería")));
        verify(categoryRepository, never()).existsByNameIgnoreCaseAndIdNot(any(), any());
    }

    @Test
    @DisplayName("When another category already uses the name, it throws DuplicateCategoryException and keeps the old name")
    void updateCategory_nameUsedByAnother_throwsDuplicate() {
        // Arrange
        Category category = fakeCategory(1L, "Herramientas");
        when(categoryRepository.findById(1L)).thenReturn(Optional.of(category));
        when(categoryRepository.existsByNameIgnoreCaseAndIdNot("Plomería", 1L)).thenReturn(true);

        // Act + Assert
        assertThrows(DuplicateCategoryException.class,
                () -> categoryService.updateCategory(1L, new CategoryRequest("Plomería")));
        assertEquals("Herramientas", category.getName());
        verify(categoryRepository, never()).flush();
    }

    @Test
    @DisplayName("When updating with a valid name, it is trimmed, saved and returned (excluding the category itself from the duplicate check)")
    void updateCategory_valid_updatesNameAndReturnsResponse() {
        // Arrange
        Category category = fakeCategory(1L, "Herramientas");
        when(categoryRepository.findById(1L)).thenReturn(Optional.of(category));
        when(categoryRepository.existsByNameIgnoreCaseAndIdNot("Plomería", 1L)).thenReturn(false);

        // Act
        CategoryOptionResponse result = categoryService.updateCategory(1L, new CategoryRequest("  Plomería  "));

        // Assert
        assertEquals("Plomería", category.getName());
        assertEquals(1L, result.id());
        assertEquals("Plomería", result.name());
        verify(categoryRepository).existsByNameIgnoreCaseAndIdNot("Plomería", 1L);   // se excluye a sí misma
        verify(categoryRepository).flush();
    }

    @Test
    @DisplayName("When the database rejects the new name on flush (concurrent request), it throws DuplicateCategoryException")
    void updateCategory_constraintViolation_throwsDuplicate() {
        // Arrange
        Category category = fakeCategory(1L, "Herramientas");
        when(categoryRepository.findById(1L)).thenReturn(Optional.of(category));
        when(categoryRepository.existsByNameIgnoreCaseAndIdNot("Plomería", 1L)).thenReturn(false);
        doThrow(new DataIntegrityViolationException("Duplicate entry")).when(categoryRepository).flush();

        // Act + Assert
        assertThrows(DuplicateCategoryException.class,
                () -> categoryService.updateCategory(1L, new CategoryRequest("Plomería")));
    }

    //  deleteCategory

    @Test
    @DisplayName("When the category has products, it throws CategoryHasProductsException and does not delete")
    void deleteCategory_hasProducts_throwsCategoryHasProducts() {
        // Arrange
        when(productRepository.existsByCategoryId(1L)).thenReturn(true);

        // Act + Assert
        assertThrows(CategoryHasProductsException.class, () -> categoryService.deleteCategory(1L));
        verify(categoryRepository, never()).deleteCategoryById(any());
    }

    @Test
    @DisplayName("When no row is deleted, it throws CategoryNotFoundException")
    void deleteCategory_noRowsDeleted_throwsCategoryNotFound() {
        // Arrange
        when(productRepository.existsByCategoryId(1L)).thenReturn(false);
        when(categoryRepository.deleteCategoryById(1L)).thenReturn(0);

        // Act + Assert
        assertThrows(CategoryNotFoundException.class, () -> categoryService.deleteCategory(1L));
    }

    @Test
    @DisplayName("When the category has no products and exists, it is deleted")
    void deleteCategory_valid_deletes() {
        // Arrange
        when(productRepository.existsByCategoryId(1L)).thenReturn(false);
        when(categoryRepository.deleteCategoryById(1L)).thenReturn(1);

        // Act + Assert
        assertDoesNotThrow(() -> categoryService.deleteCategory(1L));
        verify(categoryRepository).deleteCategoryById(1L);
    }

    @Test
    @DisplayName("When the database rejects the delete because of associated products (concurrent request), it throws CategoryHasProductsException")
    void deleteCategory_constraintViolation_throwsCategoryHasProducts() {
        // Arrange (la revisión pasó, pero otra petición ligó un producto en medio)
        when(productRepository.existsByCategoryId(1L)).thenReturn(false);
        when(categoryRepository.deleteCategoryById(1L))
                .thenThrow(new DataIntegrityViolationException("FK constraint"));

        // Act + Assert
        assertThrows(CategoryHasProductsException.class, () -> categoryService.deleteCategory(1L));
    }

    //  helpers

    private Category fakeCategory(Long id, String name) {
        Category c = new Category();
        c.setId(id);
        c.setName(name);
        return c;
    }
}