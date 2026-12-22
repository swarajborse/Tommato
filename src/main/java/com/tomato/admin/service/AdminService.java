package com.tomato.admin.service;

import com.tomato.common.exception.BadRequestException;
import com.tomato.common.exception.ResourceNotFoundException;
import com.tomato.user.dto.UserResponse;
import com.tomato.user.entity.User;
import com.tomato.user.repository.UserRepository;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AdminService {

    private final UserRepository userRepository;

    public AdminService(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    @Transactional(readOnly = true)
    public List<UserResponse> listUsers() {
        return userRepository.findAll(Sort.by(Sort.Direction.DESC, "createdAt"))
                .stream()
                .map(UserResponse::from)
                .toList();
    }

    @Transactional
    public UserResponse updateUserActiveStatus(UUID adminUserId, UUID targetUserId, boolean active) {
        if (adminUserId.equals(targetUserId) && !active) {
            throw new BadRequestException("Admin cannot deactivate their own account");
        }
        User target = userRepository.findById(targetUserId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        target.setActive(active);
        return UserResponse.from(userRepository.save(target));
    }
}
