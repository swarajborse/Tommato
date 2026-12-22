package com.tomato.user.service;

import com.tomato.common.exception.ResourceNotFoundException;
import com.tomato.user.dto.UpdateUserProfileRequest;
import com.tomato.user.dto.UserResponse;
import com.tomato.user.entity.User;
import com.tomato.user.repository.UserRepository;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UserService {

    private final UserRepository userRepository;

    public UserService(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    @Transactional(readOnly = true)
    public UserResponse getUserProfile(UUID userId) {
        return UserResponse.from(findUserOrThrow(userId));
    }

    @Transactional
    public UserResponse updateOwnProfile(UUID userId, UpdateUserProfileRequest request) {
        User user = findUserOrThrow(userId);
        user.setName(request.name().trim());
        user.setPhone(request.phone().trim());
        return UserResponse.from(userRepository.save(user));
    }

    @Transactional(readOnly = true)
    public User findUserOrThrow(UUID userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
    }
}
