package com.thors.module.returns;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cloudinary.Cloudinary;
import com.cloudinary.Uploader;
import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.returns.dto.CreateReturnRequest;
import com.thors.module.returns.dto.ProcessReturnRequest;
import com.thors.module.returns.dto.ReturnRequestResponse;
import com.thors.module.returns.dto.ReturnableOrderResponse;
import com.thors.module.returns.repository.ReturnRepository;
import com.thors.module.returns.service.ReturnService;
import com.thors.security.SessionAccess;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

/**
 * Bổ sung test cho ReturnService (tra cứu, xác nhận nhận hàng, tạo / xử lý yêu cầu hoàn, tải bằng chứng)
 * ở các nhánh chưa có trong ReturnServiceTest / TrackingPhoneVerificationTest.
 */
class ReturnServiceUnitTest {

    private static final String NUMBER = "ORD-123456";

    private ReturnRepository repo;
    private SessionAccess sessionAccess;
    private Cloudinary cloudinary;
    private ReturnService service;
    private ReturnableOrderResponse order;

    private static Account account(int id, String role) {
        return new Account(id, role, "Người dùng " + id, "hash", "u" + id + "@thors.vn", "0988888888", "Hà Nội",
                null, "ACTIVE", LocalDateTime.now(), LocalDateTime.now(), null, 1L, null);
    }

    @BeforeEach
    void setUp() {
        repo = mock(ReturnRepository.class);
        sessionAccess = mock(SessionAccess.class);
        cloudinary = mock(Cloudinary.class);
        service = new ReturnService(repo, sessionAccess, cloudinary);

        order = new ReturnableOrderResponse();
        order.setOrderId(100);
        order.setOrderNumber(NUMBER);
        order.setOrderStatus("COMPLETED");
        order.setCustomerName("Nguyễn Văn A");
        order.setCustomerPhone("0912345678");
        order.setDeliveryAddress("12 Nguyen Trai, Ha Noi");
        order.setTotalAmount(new BigDecimal("500000"));

        ReturnableOrderResponse.OrderItemDetail item = new ReturnableOrderResponse.OrderItemDetail();
        item.setOrderItemId(201);
        item.setDetailId(50);
        item.setProductName("Áo Polo Nam");
        item.setQuantityPurchased(3);
        item.setQuantityReturnedSoFar(1);
        item.setQuantityReturnable(2);
        item.setUnitPrice(new BigDecimal("250000"));
        order.setItems(List.of(item));

        when(repo.findOrderByNumber(NUMBER)).thenReturn(Optional.of(order));
    }

    private static CreateReturnRequest request(String reason, int orderItemId, Integer qty) {
        CreateReturnRequest req = new CreateReturnRequest();
        req.setOrderNumber(NUMBER);
        req.setReason(reason);
        CreateReturnRequest.ItemRequest it = new CreateReturnRequest.ItemRequest();
        it.setOrderItemId(orderItemId);
        it.setQuantityReturned(qty);
        req.setItems(List.of(it));
        return req;
    }

    private void stubInsertReturnRequest(int id) {
        when(repo.insertReturnRequest(anyInt(), any(), any(), any(), any(), anyInt(), any(), any(), any(),
                any(), any(), any(), any(), any(), any(), any())).thenReturn(id);
        ReturnRequestResponse created = new ReturnRequestResponse();
        created.setReturnRequestId(id);
        when(repo.findReturnRequestById(id)).thenReturn(Optional.of(created));
    }

    // ===== getOrderByNumber =====

    @Test
    @DisplayName("UTC-RET-001: Unknown order number (ORDER_NOT_FOUND)")
    void getOrderByNumber_notFound_throwsOrderNotFound() {
        when(repo.findOrderByNumber("NON-EXISTING")).thenReturn(Optional.empty());

        ApiException ex = assertThrows(ApiException.class, () -> service.getOrderByNumber("NON-EXISTING"));

        assertEquals(404, ex.status);
        assertEquals("ORDER_NOT_FOUND", ex.code);
        assertEquals("Không tìm thấy đơn hàng với mã: NON-EXISTING", ex.getMessage());
    }

    @Test
    @DisplayName("UTC-RET-004: Blank order number (INVALID_ORDER_NUMBER)")
    void getOrderByNumber_blank_throwsInvalidOrderNumber() {
        ApiException ex = assertThrows(ApiException.class, () -> service.getOrderByNumber("   "));

        assertEquals(400, ex.status);
        assertEquals("INVALID_ORDER_NUMBER", ex.code);
        assertEquals("Mã đơn hàng không được để trống.", ex.getMessage());
        verify(repo, never()).findOrderByNumber(any());
    }

    // ===== trackOrder =====

    @Test
    @DisplayName("UTC-RET-008: Wrong phone masks phone and address")
    void trackOrder_wrongPhone_masksPhoneAndAddress() {
        order.setCustomerPhone("0566238971");

        ReturnableOrderResponse res = service.trackOrder(NUMBER, "0000");

        assertFalse(res.isVerified());
        // Che hết 4 số cuối (là mã mở khóa), không lộ "971" như trước
        assertEquals("0566******", res.getCustomerPhone());
        assertEquals("12 Ngu******", res.getDeliveryAddress());
    }

    // ===== createReturnRequest =====

    @Test
    @DisplayName("UTC-RET-020: Customer returns another customer's order (FORBIDDEN)")
    void createReturnRequest_customerNotOrderOwner_forbidden() {
        when(sessionAccess.current()).thenReturn(account(10, "CUSTOMER"));
        order.setUserId(11);

        ApiException ex = assertThrows(ApiException.class,
                () -> service.createReturnRequest(request("Hàng lỗi", 201, 1)));

        assertEquals(403, ex.status);
        assertEquals("FORBIDDEN", ex.code);
        assertEquals("Bạn chỉ có thể yêu cầu hoàn hàng cho đơn hàng của chính mình.", ex.getMessage());
        verify(repo, never()).insertReturnRequest(anyInt(), any(), any(), any(), any(), anyInt(), any(), any(),
                any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("UTC-RET-021: Owner instant return restocks and refunds")
    void createReturnRequest_ownerInstantComplete_restocksAndRefunds() {
        when(sessionAccess.current()).thenReturn(account(1, "OWNER"));
        stubInsertReturnRequest(5);
        CreateReturnRequest req = request("Khách đổi ý", 201, 1);
        req.setInstantComplete(true);

        ReturnRequestResponse res = service.createReturnRequest(req);

        assertEquals(5, res.getReturnRequestId());
        verify(repo).insertReturnRequest(eq(100), any(), eq("Khách đổi ý"), eq("COMPLETED"), any(), eq(1), eq("RETURN"),
                any(), any(), any(), any(), any(), any(), any(), any(), any());
        verify(repo).insertReturnRequestItem(eq(5), eq(201), eq(1), eq("Khách đổi ý"), eq(1), eq(1),
                eq(new BigDecimal("250000")));
        verify(repo).restockProductDetail(50, 1);
        verify(repo).insertStockAdjustmentRestock(eq(50), eq(1), eq(1), any(), any(), any());
        verify(repo).updateReturnRequestStatus(eq(5), eq("COMPLETED"), eq(1), any());
        verify(repo).updatePaymentRefund(100, new BigDecimal("250000"));
    }

    @Test
    @DisplayName("UTC-RET-022: Blank reason (REASON_REQUIRED)")
    void createReturnRequest_blankReason_throwsReasonRequired() {
        when(sessionAccess.current()).thenReturn(account(1, "OWNER"));

        ApiException ex = assertThrows(ApiException.class,
                () -> service.createReturnRequest(request("   ", 201, 1)));

        assertEquals(400, ex.status);
        assertEquals("REASON_REQUIRED", ex.code);
        assertEquals("Lý do hoàn hàng không được để trống.", ex.getMessage());
    }

    @Test
    @DisplayName("UTC-RET-023: Quantity 0 (INVALID_QUANTITY)")
    void createReturnRequest_zeroQuantity_throwsInvalidQuantity() {
        when(sessionAccess.current()).thenReturn(account(1, "OWNER"));

        ApiException ex = assertThrows(ApiException.class,
                () -> service.createReturnRequest(request("Hàng lỗi", 201, 0)));

        assertEquals(400, ex.status);
        assertEquals("INVALID_QUANTITY", ex.code);
        assertEquals("Số lượng trả của sản phẩm Áo Polo Nam phải lớn hơn 0.", ex.getMessage());
    }

    @Test
    @DisplayName("UTC-RET-024: Customer after the 3-day window (RETURN_NOT_ALLOWED)")
    void createReturnRequest_customerAfterReturnWindow_returnNotAllowed() {
        // Hạn trả hàng là ReturnService.RETURN_DAYS (đã đổi 7 -> 3 ngày); giao từ RETURN_DAYS + 1 ngày trước là quá hạn
        when(sessionAccess.current()).thenReturn(account(10, "CUSTOMER"));
        order.setUserId(10);
        order.setDeliveredAt(LocalDateTime.of(2026, 11, 13, 9, 47, 42)); // UTC, hạn trả 16:47 16/11/2026 giờ Việt Nam

        ApiException ex = assertThrows(ApiException.class,
                () -> service.createReturnRequest(request("Hàng lỗi", 201, 1)));

        assertEquals(400, ex.status);
        assertEquals("RETURN_NOT_ALLOWED", ex.code);
        assertEquals("Đã quá hạn 3 ngày kể từ lúc giao hàng (hạn trả đến 16:47 16/11/2026). "
                + "Vui lòng liên hệ cửa hàng nếu cần hỗ trợ.", ex.getMessage());
        verify(repo, never()).insertReturnRequest(anyInt(), any(), any(), any(), any(), anyInt(), any(), any(),
                any(), any(), any(), any(), any(), any(), any(), any());
    }

    // ===== createPublicReturnRequest =====

    @Test
    @DisplayName("UTC-RET-025: Guest phone does not match (PHONE_MISMATCH)")
    void createPublicReturnRequest_phoneMismatch_rejected() {
        CreateReturnRequest req = request("Hàng lỗi", 201, 1);
        req.setCustomerPhone("9999");

        ApiException ex = assertThrows(ApiException.class, () -> service.createPublicReturnRequest(req));

        assertEquals(400, ex.status);
        assertEquals("PHONE_MISMATCH", ex.code);
        assertEquals("Số điện thoại xác thực không khớp với đơn hàng.", ex.getMessage());
    }

    @Test
    @DisplayName("UTC-RET-026: A return is already in progress (RETURN_ALREADY_EXISTS)")
    void createPublicReturnRequest_pendingReturnExists_rejected() {
        order.setActiveReturnStatus("PENDING");
        CreateReturnRequest req = request("Hàng lỗi", 201, 1);
        req.setCustomerPhone("5678");

        ApiException ex = assertThrows(ApiException.class, () -> service.createPublicReturnRequest(req));

        assertEquals(400, ex.status);
        assertEquals("RETURN_ALREADY_EXISTS", ex.code);
        assertEquals("Đơn hàng này đang có một yêu cầu hoàn trả đang được xử lý.", ex.getMessage());
    }

    @Test
    @DisplayName("UTC-RET-027: Guest request is saved as PENDING without restocking")
    void createPublicReturnRequest_guestValid_createdPendingWithoutRestock() {
        order.setOrderStatus("DELIVERED");
        order.setDeliveredAt(LocalDateTime.now(ZoneOffset.UTC).minusDays(1));
        stubInsertReturnRequest(7);
        CreateReturnRequest req = request("Hàng lỗi", 201, 1);
        req.setCustomerPhone("5678");
        req.setInstantComplete(true); // khách gửi online luôn bị ép về PENDING

        ReturnRequestResponse res = service.createPublicReturnRequest(req);

        assertEquals(7, res.getReturnRequestId());
        verify(repo).insertReturnRequest(eq(100), any(), eq("Hàng lỗi"), eq("PENDING"), any(), eq(1), eq("RETURN"),
                any(), eq("5678"), any(), any(), any(), any(), any(), any(), any());
        verify(repo).insertReturnRequestItem(eq(7), eq(201), eq(1), eq("Hàng lỗi"), eq(0), eq(0),
                eq(new BigDecimal("250000")));
        verify(repo, never()).restockProductDetail(anyInt(), anyInt());
        verify(repo, never()).updateReturnRequestStatus(anyInt(), any(), any(), any());
    }

    // ===== processReturnRequest =====

    private ReturnRequestResponse existingReturn(String status) {
        ReturnRequestResponse r = new ReturnRequestResponse();
        r.setReturnRequestId(10);
        r.setOrderId(100);
        r.setOrderNumber(NUMBER);
        r.setStatus(status);
        ReturnRequestResponse.ItemDetail item = new ReturnRequestResponse.ItemDetail();
        item.setReturnRequestItemId(501);
        item.setDetailId(50);
        item.setQuantityReturned(2);
        item.setUnitPrice(new BigDecimal("250000"));
        item.setRefundAmount(new BigDecimal("500000"));
        r.setItems(List.of(item));
        when(repo.findReturnRequestById(10)).thenReturn(Optional.of(r));
        return r;
    }

    private static ProcessReturnRequest complete(int received, int restocked, BigDecimal refund) {
        ProcessReturnRequest req = new ProcessReturnRequest();
        req.setAction("COMPLETE");
        ProcessReturnRequest.ProcessItemRequest it = new ProcessReturnRequest.ProcessItemRequest();
        it.setReturnRequestItemId(501);
        it.setQuantityReceived(received);
        it.setQuantityRestocked(restocked);
        it.setRefundAmount(refund);
        req.setItems(List.of(it));
        return req;
    }

    private static ProcessReturnRequest action(String action) {
        ProcessReturnRequest req = new ProcessReturnRequest();
        req.setAction(action);
        return req;
    }

    @Test
    @DisplayName("UTC-RET-029: Customer and the removed STAFF role cannot process returns (FORBIDDEN)")
    void processReturnRequest_customer_forbidden() {
        // STAFF đã bị bỏ khỏi hệ thống (thay bằng FAMILY_MEMBER) nên cũng bị chặn như khách
        for (String role : java.util.List.of("CUSTOMER", "STAFF")) {
            when(sessionAccess.current()).thenReturn(account(10, role));

            ApiException ex = assertThrows(ApiException.class,
                    () -> service.processReturnRequest(10, action("APPROVE")));

            assertEquals(403, ex.status);
            assertEquals("FORBIDDEN", ex.code);
            assertEquals("Chỉ Quản lý (Owner/Admin) hoặc Thành viên gia đình mới có quyền xử lý hoàn hàng.", ex.getMessage());
        }
        verify(repo, never()).findReturnRequestById(anyInt());
    }

    @Test
    @DisplayName("UTC-RET-030: Approve a pending request (lower-case action)")
    void processReturnRequest_approvePending_statusApproved() {
        when(sessionAccess.current()).thenReturn(account(1, "OWNER"));
        existingReturn("PENDING");

        ReturnRequestResponse res = service.processReturnRequest(10, action("approve"));

        assertNotNull(res);
        verify(repo).updateReturnRequestStatus(eq(10), eq("APPROVED"), eq(1), any());
    }

    @Test
    @DisplayName("UTC-RET-031: Approve a completed request (INVALID_STATE)")
    void processReturnRequest_approveCompleted_invalidState() {
        when(sessionAccess.current()).thenReturn(account(1, "OWNER"));
        existingReturn("COMPLETED");

        ApiException ex = assertThrows(ApiException.class,
                () -> service.processReturnRequest(10, action("APPROVE")));

        assertEquals(400, ex.status);
        assertEquals("INVALID_STATE", ex.code);
        assertEquals("Chỉ có thể phê duyệt yêu cầu ở trạng thái Chờ xử lý (PENDING).", ex.getMessage());
        verify(repo, never()).updateReturnRequestStatus(anyInt(), any(), any(), any());
    }

    @Test
    @DisplayName("UTC-RET-036: Receive before approval (INVALID_STATE)")
    void processReturnRequest_receiveBeforeApprove_rejected() {
        // Không nhảy cóc: còn Chờ duyệt thì chưa được ghi nhận đã nhận hàng
        when(sessionAccess.current()).thenReturn(account(1, "OWNER"));
        existingReturn("PENDING");

        ApiException ex = assertThrows(ApiException.class,
                () -> service.processReturnRequest(10, action("RECEIVE")));

        assertEquals(400, ex.status);
        assertEquals("INVALID_STATE", ex.code);
        assertEquals("Chỉ ghi nhận đã nhận hàng sau khi cửa hàng đã duyệt yêu cầu.", ex.getMessage());
        verify(repo, never()).updateReturnRequestStatus(anyInt(), eq("RECEIVED"), anyInt(), any());
    }

    @Test
    @DisplayName("UTC-RET-037: Complete before the goods arrive (INVALID_STATE)")
    void processReturnRequest_completeBeforeReceive_rejected() {
        // Không nhảy cóc: đã duyệt nhưng hàng chưa về shop thì chưa được nhập kho / hoàn tiền
        when(sessionAccess.current()).thenReturn(account(1, "OWNER"));
        existingReturn("APPROVED");

        ApiException ex = assertThrows(ApiException.class,
                () -> service.processReturnRequest(10, complete(2, 2, new BigDecimal("500000"))));

        assertEquals(400, ex.status);
        assertEquals("INVALID_STATE", ex.code);
        assertEquals("Chỉ kiểm hàng, nhập kho và hoàn tiền sau khi đã xác nhận nhận hàng về shop.", ex.getMessage());
        verify(repo, never()).updatePaymentRefund(anyInt(), any());
        verify(repo, never()).restockProductDetail(anyInt(), anyInt());
    }

    @Test
    @DisplayName("UTC-RET-032: Complete twice (ALREADY_COMPLETED)")
    void processReturnRequest_completeAlreadyCompleted_rejected() {
        when(sessionAccess.current()).thenReturn(account(1, "OWNER"));
        existingReturn("COMPLETED");

        ApiException ex = assertThrows(ApiException.class,
                () -> service.processReturnRequest(10, complete(2, 2, new BigDecimal("500000"))));

        assertEquals(400, ex.status);
        assertEquals("ALREADY_COMPLETED", ex.code);
        assertEquals("Yêu cầu hoàn hàng này đã được hoàn tất trước đó.", ex.getMessage());
        verify(repo, never()).restockProductDetail(anyInt(), anyInt());
    }

    @Test
    @DisplayName("UTC-RET-033: Received more than requested (INVALID_RECEIVED_QTY)")
    void processReturnRequest_receivedMoreThanReturned_rejected() {
        when(sessionAccess.current()).thenReturn(account(1, "OWNER"));
        existingReturn("RECEIVED");

        ApiException ex = assertThrows(ApiException.class,
                () -> service.processReturnRequest(10, complete(3, 0, new BigDecimal("500000"))));

        assertEquals(400, ex.status);
        assertEquals("INVALID_RECEIVED_QTY", ex.code);
        assertEquals("Số lượng nhận không được vượt quá số lượng yêu cầu trả.", ex.getMessage());
        verify(repo, never()).updatePaymentRefund(anyInt(), any());
    }

    @Test
    @DisplayName("UTC-RET-034: Restocked more than received (INVALID_RESTOCKED_QTY)")
    void processReturnRequest_restockedMoreThanReceived_rejected() {
        when(sessionAccess.current()).thenReturn(account(1, "OWNER"));
        existingReturn("RECEIVED");

        ApiException ex = assertThrows(ApiException.class,
                () -> service.processReturnRequest(10, complete(2, 3, new BigDecimal("500000"))));

        assertEquals(400, ex.status);
        assertEquals("INVALID_RESTOCKED_QTY", ex.code);
        assertEquals("Số lượng nhập lại kho không được vượt quá số lượng thực nhận.", ex.getMessage());
        verify(repo, never()).restockProductDetail(anyInt(), anyInt());
    }

    @Test
    @DisplayName("UTC-RET-035: Negative refund (INVALID_REFUND_AMOUNT)")
    void processReturnRequest_negativeRefund_rejected() {
        when(sessionAccess.current()).thenReturn(account(1, "OWNER"));
        existingReturn("RECEIVED");

        ApiException ex = assertThrows(ApiException.class,
                () -> service.processReturnRequest(10, complete(2, 2, new BigDecimal("-1"))));

        assertEquals(400, ex.status);
        assertEquals("INVALID_REFUND_AMOUNT", ex.code);
        assertEquals("Số tiền hoàn không được âm.", ex.getMessage());
        verify(repo, never()).updatePaymentRefund(anyInt(), any());
    }

    // ===== uploadEvidence =====

    @Test
    @DisplayName("UTC-RET-062: Empty evidence file (FILE_EMPTY)")
    void uploadEvidence_emptyFile_rejected() {
        MultipartFile file = new MockMultipartFile("file", "a.png", "image/png", new byte[0]);

        ApiException ex = assertThrows(ApiException.class, () -> service.uploadEvidence(file));

        assertEquals(400, ex.status);
        assertEquals("FILE_EMPTY", ex.code);
        assertEquals("Vui lòng chọn ảnh hoặc video.", ex.getMessage());
    }

    @Test
    @DisplayName("UTC-RET-063: Evidence over 25 MB (FILE_TOO_LARGE)")
    void uploadEvidence_over25MB_rejected() {
        MultipartFile file = mock(MultipartFile.class);
        when(file.isEmpty()).thenReturn(false);
        when(file.getSize()).thenReturn(25L * 1024 * 1024 + 1);
        when(file.getContentType()).thenReturn("video/mp4");

        ApiException ex = assertThrows(ApiException.class, () -> service.uploadEvidence(file));

        assertEquals(400, ex.status);
        assertEquals("FILE_TOO_LARGE", ex.code);
        assertEquals("Dung lượng tệp tối đa là 25MB.", ex.getMessage());
        verify(cloudinary, never()).uploader();
    }

    @Test
    @DisplayName("UTC-RET-064: PDF evidence (FILE_TYPE_INVALID)")
    void uploadEvidence_pdf_rejected() {
        MultipartFile file = new MockMultipartFile("file", "hoadon.pdf", "application/pdf", new byte[] {1, 2, 3});

        ApiException ex = assertThrows(ApiException.class, () -> service.uploadEvidence(file));

        assertEquals(400, ex.status);
        assertEquals("FILE_TYPE_INVALID", ex.code);
        assertEquals("Chỉ nhận tệp ảnh hoặc video.", ex.getMessage());
        verify(cloudinary, never()).uploader();
    }

    @Test
    @DisplayName("UTC-RET-065: PNG evidence is uploaded to Cloudinary")
    void uploadEvidence_png_uploadedToCloudinary() throws Exception {
        Uploader uploader = mock(Uploader.class);
        when(cloudinary.uploader()).thenReturn(uploader);
        when(uploader.upload(any(), anyMap())).thenReturn(Map.of(
                "secure_url", "https://res.cloudinary.com/test-cloud/image/upload/thors/returns/loi.png",
                "resource_type", "image"));
        MultipartFile file = new MockMultipartFile("file", "loi.png", "image/png", new byte[1024]);

        Map<String, Object> res = service.uploadEvidence(file);

        assertEquals("https://res.cloudinary.com/test-cloud/image/upload/thors/returns/loi.png", res.get("url"));
        assertEquals("image", res.get("resourceType"));
        verify(uploader).upload(any(), eq(Map.of("folder", "thors/returns", "resource_type", "auto")));
    }
    // ===== Sửa thông tin nhận tiền (khách nhập sai) =====

    private static com.thors.module.returns.dto.UpdateRefundInfoRequest refundInfo(String bank, String account, String name) {
        com.thors.module.returns.dto.UpdateRefundInfoRequest req = new com.thors.module.returns.dto.UpdateRefundInfoRequest();
        req.setBankCode(bank);
        req.setBankAccountNumber(account);
        req.setBankAccountName(name);
        return req;
    }

    @Test
    @DisplayName("UTC-RET-044: Family member fixes the refund account")
    void updateRefundInfo_familyMemberFixesWrongAccount_savedAndAudited() {
        when(sessionAccess.current()).thenReturn(account(1, "FAMILY_MEMBER"));
        existingReturn("RECEIVED");

        service.updateRefundInfo(10, refundInfo("VCB", "0123 456 789", "Nguyễn Văn Đông"));

        // số tài khoản bỏ khoảng trắng, tên viết hoa bỏ dấu như ngân hàng hiển thị
        verify(repo).updateRefundInfo(10, "VCB", "0123456789", "NGUYEN VAN DONG");
        verify(repo).audit(eq(1), eq("RETURN_REFUND_INFO_UPDATED"), eq(10), any());
    }

    @Test
    @DisplayName("UTC-RET-045: Customer cannot edit refund info (FORBIDDEN)")
    void updateRefundInfo_customerForbidden() {
        when(sessionAccess.current()).thenReturn(account(5, "CUSTOMER"));

        ApiException ex = assertThrows(ApiException.class,
                () -> service.updateRefundInfo(10, refundInfo("VCB", "0123456789", "A")));

        assertEquals(403, ex.status);
        assertEquals("FORBIDDEN", ex.code);
        assertEquals("Chỉ Quản lý hoặc Thành viên gia đình mới sửa được thông tin nhận tiền.", ex.getMessage());
        verify(repo, never()).updateRefundInfo(anyInt(), any(), any(), any());
    }

    @Test
    @DisplayName("UTC-RET-046: Refund info of a completed request (INVALID_STATE)")
    void updateRefundInfo_completedRequest_rejected() {
        when(sessionAccess.current()).thenReturn(account(1, "OWNER"));
        existingReturn("COMPLETED");

        ApiException ex = assertThrows(ApiException.class,
                () -> service.updateRefundInfo(10, refundInfo("VCB", "0123456789", "A")));

        assertEquals(400, ex.status);
        assertEquals("INVALID_STATE", ex.code);
        assertEquals("Yêu cầu đã hoàn tất hoặc đã bị từ chối nên không sửa thông tin nhận tiền được nữa.", ex.getMessage());
        verify(repo, never()).updateRefundInfo(anyInt(), any(), any(), any());
    }

    @Test
    @DisplayName("UTC-RET-047: Invalid account number (INVALID_ACCOUNT_NUMBER)")
    void updateRefundInfo_invalidAccountNumber_rejected() {
        when(sessionAccess.current()).thenReturn(account(1, "OWNER"));
        existingReturn("APPROVED");

        ApiException ex = assertThrows(ApiException.class,
                () -> service.updateRefundInfo(10, refundInfo("VCB", "12ab", "A")));

        assertEquals(400, ex.status);
        assertEquals("INVALID_ACCOUNT_NUMBER", ex.code);
        assertEquals("Số tài khoản chỉ gồm chữ số, từ 6 đến 20 số.", ex.getMessage());
    }
    @Test
    @DisplayName("UTC-RET-075: Item not in the order (ITEM_NOT_IN_ORDER)")
    void createReturnRequest_itemNotInOrder_rejected() {
        when(sessionAccess.current()).thenReturn(account(1, "OWNER"));

        ApiException ex = assertThrows(ApiException.class,
                () -> service.createReturnRequest(request("Hàng lỗi", 999, 1)));

        assertEquals(400, ex.status);
        assertEquals("ITEM_NOT_IN_ORDER", ex.code);
        assertEquals("Sản phẩm không thuộc đơn hàng " + NUMBER, ex.getMessage());
    }

    @Test
    @DisplayName("UTC-RET-076: Unknown action (UNKNOWN_ACTION)")
    void processReturnRequest_unknownAction_rejected() {
        when(sessionAccess.current()).thenReturn(account(1, "OWNER"));
        existingReturn("PENDING");

        ApiException ex = assertThrows(ApiException.class,
                () -> service.processReturnRequest(10, action("cancel")));

        assertEquals(400, ex.status);
        assertEquals("UNKNOWN_ACTION", ex.code);
        assertEquals("Hành động không hợp lệ: CANCEL. Hỗ trợ: APPROVE, REJECT, RECEIVE, COMPLETE.", ex.getMessage());
        verify(repo, never()).updateReturnRequestStatus(anyInt(), any(), any(), any());
    }
}
