package com.rotacultural.rcservice.dtos.users;

import com.rotacultural.rcservice.entities.enums.Role;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@AllArgsConstructor
@NoArgsConstructor
public class UserReq {
    @Size(max = 150)
    @NotBlank
    private String name;

    @NotBlank
    @Email
    @Size(max = 150)
    private String email;

    @NotBlank(message = "A senha é obrigatória")
    @Size(min = PasswordPolicy.MIN, max = PasswordPolicy.MAX, message = PasswordPolicy.SIZE_MESSAGE)
    @Pattern(regexp = PasswordPolicy.REGEX, message = PasswordPolicy.MESSAGE)
    private String password;

    @Size(max = 11)
    private String cep;

    private Role role;

    private Boolean requestNative;

    @Size(max = 500)
    private String bio;

    @Size(max = 100, message = "A cidade deve ter até 100 caracteres")
    private String city;

    @Pattern(regexp = "^$|^[A-Za-z]{2}$", message = "Informe a UF com 2 letras")
    private String state;
}
