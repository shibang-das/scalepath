package demo;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import java.util.stream.IntStream;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("scalepath")
class PaginationIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired ProductRepository repository;

    @Test void generatedEndpointBoundsAndOrdersData() throws Exception {
        repository.deleteAll();
        repository.saveAll(IntStream.range(0, 125).mapToObj(i -> new Product("Product " + i)).toList());
        var first = mvc.perform(get("/products"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content.length()").value(20))
                .andExpect(jsonPath("$.totalElements").value(125)).andExpect(jsonPath("$.size").value(20)).andReturn();
        mvc.perform(get("/products").param("size", "100000"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.size").value(100))
                .andExpect(jsonPath("$.content.length()").value(100));
        mvc.perform(get("/products").param("page", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content[0].name").value("Product 20"));
        assertThat(first.getResponse().getContentAsString()).contains("Product 0");
    }
}
