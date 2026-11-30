package com.thors.module.returns.dto;

/**
 * Body của PUT /api/returns/{id}/refund-info: nhân viên sửa thông tin nhận tiền hoàn khi khách nhập sai
 * (sau khi gọi điện xác nhận lại với khách). Ai sửa, lúc nào được ghi vào audit_log.
 */
public class UpdateRefundInfoRequest {
    private String bankCode;
    private String bankAccountNumber;
    private String bankAccountName;

    public String getBankCode() {
        return bankCode;
    }

    public void setBankCode(String bankCode) {
        this.bankCode = bankCode;
    }

    public String getBankAccountNumber() {
        return bankAccountNumber;
    }

    public void setBankAccountNumber(String bankAccountNumber) {
        this.bankAccountNumber = bankAccountNumber;
    }

    public String getBankAccountName() {
        return bankAccountName;
    }

    public void setBankAccountName(String bankAccountName) {
        this.bankAccountName = bankAccountName;
    }
}
