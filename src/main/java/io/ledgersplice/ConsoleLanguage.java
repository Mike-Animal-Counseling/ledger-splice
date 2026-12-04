package io.ledgersplice;

import java.util.Locale;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.i18n.CookieLocaleResolver;
import org.springframework.web.servlet.i18n.LocaleChangeInterceptor;

@Configuration
class ConsoleLanguage implements WebMvcConfigurer {
    @Bean
    CookieLocaleResolver localeResolver() {
        var resolver = new CookieLocaleResolver("ledger_language") {
            @Override
            protected Locale parseLocaleValue(String value) {
                return supportedLocale(value);
            }
        };
        resolver.setDefaultLocale(Locale.ENGLISH);
        return resolver;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        var language = new LocaleChangeInterceptor() {
            @Override
            protected Locale parseLocaleValue(String value) {
                return supportedLocale(value);
            }
        };
        language.setParamName("lang");
        language.setHttpMethods("GET");
        registry.addInterceptor(language).addPathPatterns("/", "/runs/*");
    }

    private static Locale supportedLocale(String value) {
        return "zh-CN".equalsIgnoreCase(value) ? Locale.SIMPLIFIED_CHINESE : Locale.ENGLISH;
    }
}
