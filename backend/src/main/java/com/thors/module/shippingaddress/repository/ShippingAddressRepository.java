package com.thors.module.shippingaddress.repository;

import com.thors.module.shippingaddress.entity.ShippingAddressEntity;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ShippingAddressRepository extends JpaRepository<ShippingAddressEntity, Integer> {
    List<ShippingAddressEntity> findByUserIdAndDeletedFlagOrderByDefaultFlagDescCreatedAtDescAddressIdDesc(
            int userId, int deletedFlag);

    Optional<ShippingAddressEntity> findByAddressIdAndUserIdAndDeletedFlag(int addressId, int userId, int deletedFlag);

    long countByUserIdAndDeletedFlag(int userId, int deletedFlag);

    // Các địa chỉ chưa xóa của khách, mặc định đứng đầu rồi mới nhất trước
    default List<ShippingAddressEntity> findActiveByUser(int userId) {
        return findByUserIdAndDeletedFlagOrderByDefaultFlagDescCreatedAtDescAddressIdDesc(userId, 0);
    }

    // Một địa chỉ chưa xóa của khách
    default Optional<ShippingAddressEntity> findActive(int userId, int addressId) {
        return findByAddressIdAndUserIdAndDeletedFlag(addressId, userId, 0);
    }

    // Số địa chỉ chưa xóa của khách
    default int countActive(int userId) {
        return (int) countByUserIdAndDeletedFlag(userId, 0);
    }

    // Các số điện thoại khách đã dùng (trong tài khoản và địa chỉ), để chấp nhận số cũ không đúng mẫu
    @Query(nativeQuery = true, value = """
            SELECT phone FROM `user` WHERE user_id = :userId AND phone IS NOT NULL
            UNION SELECT phone FROM shipping_address WHERE user_id = :userId AND is_deleted = 0""")
    List<String> knownPhones(@Param("userId") int userId);

    // Khóa tài khoản khách để các thao tác địa chỉ của cùng khách chạy lần lượt
    @Query(nativeQuery = true, value = "SELECT user_id FROM `user` WHERE user_id = :userId FOR UPDATE")
    List<Integer> lockCustomer(@Param("userId") int userId);

    // Bỏ địa chỉ mặc định hiện tại (phải chạy trước markDefault vì DB chỉ cho 1 địa chỉ mặc định)
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update ShippingAddressEntity a set a.defaultFlag = 0 where a.userId = :userId and a.defaultFlag = 1")
    int clearDefault(@Param("userId") int userId);

    // Đặt một địa chỉ làm mặc định
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update ShippingAddressEntity a set a.defaultFlag = 1"
            + " where a.userId = :userId and a.addressId = :addressId and a.deletedFlag = 0")
    int markDefault(@Param("userId") int userId, @Param("addressId") int addressId);

}
