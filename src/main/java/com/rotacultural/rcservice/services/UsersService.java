package com.rotacultural.rcservice.services;

import com.rotacultural.rcservice.dtos.trips.TripResp;
import com.rotacultural.rcservice.dtos.users.UserReq;
import com.rotacultural.rcservice.dtos.users.UserResp;
import com.rotacultural.rcservice.dtos.users.UserRespTrip;
import com.rotacultural.rcservice.dtos.users.PasswordChangeReq;
import com.rotacultural.rcservice.dtos.users.UserUpdateReq;
import com.rotacultural.rcservice.entities.Places;
import com.rotacultural.rcservice.entities.Trips;
import com.rotacultural.rcservice.entities.Users;
import com.rotacultural.rcservice.entities.enums.Role;
import com.rotacultural.rcservice.repositories.FavoritesRepository;
import com.rotacultural.rcservice.repositories.FeedbacksRepository;
import com.rotacultural.rcservice.repositories.ItineraryRepository;
import com.rotacultural.rcservice.repositories.PlaceImageRepository;
import com.rotacultural.rcservice.repositories.PlaceReportsRepository;
import com.rotacultural.rcservice.repositories.PlacesRepository;
import com.rotacultural.rcservice.repositories.PreferencesRepository;
import com.rotacultural.rcservice.repositories.TripsRepository;
import com.rotacultural.rcservice.repositories.UsersRepository;
import jakarta.persistence.EntityNotFoundException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@Service
public class UsersService {

    private final UsersRepository usersRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuthService authService;
    private final FavoritesRepository favoritesRepository;
    private final FeedbacksRepository feedbacksRepository;
    private final PlaceReportsRepository reportsRepository;
    private final PreferencesRepository preferencesRepository;
    private final ItineraryRepository itineraryRepository;
    private final TripsRepository tripsRepository;
    private final PlacesRepository placesRepository;
    private final PlaceImageRepository placeImageRepository;

    public UsersService(
            UsersRepository usersRepository,
            PasswordEncoder passwordEncoder,
            AuthService authService,
            FavoritesRepository favoritesRepository,
            FeedbacksRepository feedbacksRepository,
            PlaceReportsRepository reportsRepository,
            PreferencesRepository preferencesRepository,
            ItineraryRepository itineraryRepository,
            TripsRepository tripsRepository,
            PlacesRepository placesRepository,
            PlaceImageRepository placeImageRepository
    ) {
        this.usersRepository = usersRepository;
        this.passwordEncoder = passwordEncoder;
        this.authService = authService;
        this.favoritesRepository = favoritesRepository;
        this.feedbacksRepository = feedbacksRepository;
        this.reportsRepository = reportsRepository;
        this.preferencesRepository = preferencesRepository;
        this.itineraryRepository = itineraryRepository;
        this.tripsRepository = tripsRepository;
        this.placesRepository = placesRepository;
        this.placeImageRepository = placeImageRepository;
    }

    public UserResp create(UserReq req) {
        String email = req.getEmail().trim();

        if (usersRepository.existsByEmailIgnoreCase(email)) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Este e-mail já está cadastrado"
            );
        }

        if (req.getRole() == Role.ADMIN) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Não é permitido criar conta com perfil ADMIN no cadastro público"
            );
        }

        boolean requestedNative = req.getRole() == Role.NATIVO
                || Boolean.TRUE.equals(req.getRequestNative());

        String city = trimToNull(req.getCity());
        String state = normalizeState(req.getState());
        if (requestedNative && (city == null || state == null)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Informe a cidade e a UF de origem para solicitar o perfil Nativo"
            );
        }

        Users user = new Users();
        user.setName(req.getName().trim());
        user.setEmail(email);
        checkPasswordBytes(req.getPassword());
        user.setPassword(passwordEncoder.encode(req.getPassword()));
        user.setCep(req.getCep());
        // Fluxo seguro: toda conta pública inicia como USUARIO; solicitação de NATIVO aguarda aprovação do ADMIN
        user.setRole(Role.USUARIO);
        user.setNativeRequested(requestedNative);
        user.setBio(req.getBio());
        user.setCity(city);
        user.setState(state);

        return toResponse(usersRepository.save(user));
    }

    public List<UserResp> getAll() {
        return usersRepository.findAll()
                .stream()
                .map(this::toResponse)
                .toList();
    }

    public UserResp getById(long id) {
        authService.requireOwnerOrAdmin(id);

        Users usuario = usersRepository.findById(id)
                .orElseThrow(() -> new EntityNotFoundException("Usuário não encontrado"));

        return toResponse(usuario);
    }

    public List<UserResp> getByCep(String cep) {
        List<Users> user = usersRepository.findByCep(cep);

        if (user.isEmpty()) {
            throw new EntityNotFoundException("CEP não encontrado");
        }

        return user.stream()
                .map(this::toResponse)
                .toList();
    }

    public UserResp update(long id, UserUpdateReq req) {
        authService.requireOwnerOrAdmin(id);

        Users user = usersRepository.findById(id)
                .orElseThrow(() -> new EntityNotFoundException("Usuário não encontrado"));

        String email = req.getEmail().trim();
        if (usersRepository.existsByEmailIgnoreCaseAndIdUserNot(email, id)) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Este e-mail já pertence a outro usuário"
            );
        }

        String city = trimToNull(req.getCity());
        String state = normalizeState(req.getState());
        boolean originChanged = !java.util.Objects.equals(city, user.getCity())
                || !java.util.Objects.equals(state, user.getState());
        // O selo "Nativo de {cidade}" depende da cidade aprovada: o NATIVO não pode trocá-la sozinho.
        if (originChanged && user.getRole() == Role.NATIVO && !authService.isAdmin()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Para mudar a cidade de origem de um perfil Nativo, fale com o administrador"
            );
        }

        user.setName(req.getName().trim());
        user.setEmail(email);
        user.setCep(req.getCep());
        user.setBio(req.getBio());
        user.setCity(city);
        user.setState(state);

        return toResponse(usersRepository.save(user));
    }

    /** Troca a senha do próprio usuário logado; exige a senha atual. */
    public void changeOwnPassword(PasswordChangeReq req) {
        Users user = authService.getCurrentUser();

        if (!passwordEncoder.matches(req.getCurrentPassword(), user.getPassword())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Senha atual incorreta");
        }
        if (req.getCurrentPassword().equals(req.getNewPassword())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A nova senha deve ser diferente da atual");
        }

        checkPasswordBytes(req.getNewPassword());
        user.setPassword(passwordEncoder.encode(req.getNewPassword()));
        usersRepository.save(user);
    }

    @Transactional
    public UserResp updateRole(long id, Role newRole) {
        if (!authService.isAdmin()) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Somente administradores podem alterar perfis de usuário"
            );
        }
        if (newRole == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Informe o novo perfil");
        }
        Users admin = authService.getCurrentUser();
        if (admin.getIdUser().equals(id)) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Você não pode alterar o seu próprio perfil. Peça a outro administrador."
            );
        }

        // Trava os administradores até o fim da transação: duas remoções simultâneas
        // não conseguem deixar o sistema sem nenhum ADMIN.
        List<Users> admins = usersRepository.findByRoleForUpdate(Role.ADMIN);
        Users user = usersRepository.findById(id)
                .orElseThrow(() -> new EntityNotFoundException("Usuário não encontrado"));
        if (user.getRole() == Role.ADMIN && newRole != Role.ADMIN && admins.size() <= 1) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Não é possível remover o último administrador"
            );
        }

        user.setRole(newRole);
        user.setNativeRequested(false);

        return toResponse(usersRepository.save(user));
    }

    @Transactional
    public void delete(long id) {
        authService.requireOwnerOrAdmin(id);

        List<Users> admins = usersRepository.findByRoleForUpdate(Role.ADMIN);
        Users user = usersRepository.findById(id)
                .orElseThrow(() -> new EntityNotFoundException("Usuário não encontrado"));
        if (user.getRole() == Role.ADMIN) {
            if (authService.getCurrentUser().getIdUser().equals(id)) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Um administrador não pode excluir a própria conta. Peça a outro administrador."
                );
            }
            if (admins.size() <= 1) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Não é possível excluir o último administrador"
                );
            }
        }

        favoritesRepository.deleteByUser_IdUser(id);
        feedbacksRepository.deleteByUser_IdUser(id);
        reportsRepository.deleteByUser_IdUser(id);

        List<Trips> trips = tripsRepository.findByUser_IdUserOrderByDateCreateDesc(id);
        for (Trips trip : trips) {
            preferencesRepository.deleteByTrips_IdTrip(trip.getIdTrip());
            itineraryRepository.deleteByTrip_IdTrip(trip.getIdTrip());
        }
        tripsRepository.deleteByUser_IdUser(id);

        List<Places> createdPlaces = placesRepository.findByCreateBy_IdUserOrderByDateCreateDesc(id);
        for (Places place : createdPlaces) {
            Long locId = place.getIdLoc();
            favoritesRepository.deleteByPlace_IdLoc(locId);
            feedbacksRepository.deleteByPlaces_IdLoc(locId);
            reportsRepository.deleteByPlace_IdLoc(locId);
            itineraryRepository.deleteByLocale_IdLoc(locId);
            placeImageRepository.deleteByPlace_IdLoc(locId);
            placesRepository.delete(place);
        }

        usersRepository.delete(user);
    }

    @Transactional(readOnly = true)
    public List<UserRespTrip> getAllTrip() {
        return usersRepository.findAll().stream().map(user -> {
            UserRespTrip response = new UserRespTrip();

            response.setId(user.getIdUser());
            response.setName(user.getName());
            response.setEmail(user.getEmail());
            response.setCep(user.getCep());
            response.setBio(user.getBio());
            response.setRole(user.getRole());
            response.setNativeRequested(Boolean.TRUE.equals(user.getNativeRequested()));
            response.setDateCreate(user.getDateCreate());

            List<TripResp> trips = tripsRepository.findByUser_IdUserOrderByDateCreateDesc(user.getIdUser())
                    .stream()
                    .map(TripResp::new)
                    .toList();

            response.setTrips(trips);

            return response;
        }).toList();
    }

    private UserResp toResponse(Users user) {
        return authService.toUserResponse(user);
    }

    private String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private String normalizeState(String value) {
        String state = trimToNull(value);
        return state == null ? null : state.toUpperCase(java.util.Locale.ROOT);
    }

    // O BCrypt só aceita até 72 bytes; letras acentuadas ocupam 2 bytes em UTF-8.
    private void checkPasswordBytes(String password) {
        if (password != null && password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "A senha é longa demais: use até 72 caracteres sem acento");
        }
    }
}
