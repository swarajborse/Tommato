package com.tomato.common.validation;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ValidatorsTest {

    private final StrongPasswordValidator passwordValidator = new StrongPasswordValidator();
    private final ValidPhoneNumberValidator phoneValidator = new ValidPhoneNumberValidator();

    @Test
    void shouldValidateStrongPasswordRules() {
        assertThat(passwordValidator.isValid("StrongPassword123", null)).isTrue();
        assertThat(passwordValidator.isValid("ValidPass1", null)).isTrue();

        assertThat(passwordValidator.isValid(null, null)).isFalse();
        assertThat(passwordValidator.isValid("   ", null)).isFalse();
        assertThat(passwordValidator.isValid("Short1A", null)).isFalse();
        assertThat(passwordValidator.isValid("alllowercase123", null)).isFalse();
        assertThat(passwordValidator.isValid("ALLUPPERCASE123", null)).isFalse();
        assertThat(passwordValidator.isValid("NoDigitsPassword", null)).isFalse();
        assertThat(passwordValidator.isValid("A".repeat(73) + "a1", null)).isFalse();
    }

    @Test
    void shouldValidatePhoneNumberFormats() {
        assertThat(phoneValidator.isValid("9876543210", null)).isTrue();
        assertThat(phoneValidator.isValid("+919876543210", null)).isTrue();
        assertThat(phoneValidator.isValid("+14155552671", null)).isTrue();

        assertThat(phoneValidator.isValid(null, null)).isFalse();
        assertThat(phoneValidator.isValid("12345", null)).isFalse();
        assertThat(phoneValidator.isValid("abcdefghij", null)).isFalse();
        assertThat(phoneValidator.isValid("+0123456789", null)).isFalse();
        assertThat(phoneValidator.isValid("0000000000", null)).isFalse();
    }
}
