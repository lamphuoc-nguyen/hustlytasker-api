package xyz.hustlytasker.support;

import org.springframework.test.context.bean.override.mockito.MockitoBean;
import xyz.hustlytasker.common.fx.FxRateService;

/** Shared context for pricing tests that verify whether a currency-only patch calls conversion. */
public abstract class AbstractFxIntegrationTest extends AbstractIntegrationTest {
    @MockitoBean
    protected FxRateService fx;
}
