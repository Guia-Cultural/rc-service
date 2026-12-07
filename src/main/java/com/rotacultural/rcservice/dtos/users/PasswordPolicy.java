package com.rotacultural.rcservice.dtos.users;

/**
 * Regra única de senha, usada no cadastro e na troca de senha.
 * Baseada no exercício de validação com Regex (maiúscula, minúscula, número e caractere especial),
 * com mínimo de 8 caracteres e máximo de 72 (limite do BCrypt).
 */
public final class PasswordPolicy {

    public static final int MIN = 8;
    public static final int MAX = 72;

    /** Pelo menos uma minúscula, uma maiúscula, um número e um caractere que não seja letra nem número. */
    public static final String REGEX = "^(?=.*[a-z])(?=.*[A-Z])(?=.*[0-9])(?=.*[^A-Za-z0-9]).+$";

    public static final String MESSAGE =
            "A senha deve ter letra maiúscula, letra minúscula, número e caractere especial";

    public static final String SIZE_MESSAGE = "A senha deve ter de 8 a 72 caracteres";

    private PasswordPolicy() {
    }
}
