
package com.rotacultural.rcservice.dtos.users;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class UserUpdateReq {

    @NotBlank
    @Size(max = 150)
    private String name;

    @NotBlank
    @Email
    @Size(max = 150)
    private String email;

    @Size(max = 11)
    private String cep;

    @Size(max = 500)
    private String bio;

    @Size(max = 100, message = "A cidade deve ter até 100 caracteres")
    private String city;

    @Pattern(regexp = "^$|^[A-Za-z]{2}$", message = "Informe a UF com 2 letras")
    private String state;
}
