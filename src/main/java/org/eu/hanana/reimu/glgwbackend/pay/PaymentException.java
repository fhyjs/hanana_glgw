package org.eu.hanana.reimu.glgwbackend.pay;

/**
 * 支付流程里的业务异常。message 可以直接展示给已登录用户，
 * 不包含商户私钥、平台公钥等敏感配置内容。
 */
public class PaymentException extends Exception {
    public PaymentException(String message) {
        super(message);
    }

    public PaymentException(String message, Throwable cause) {
        super(message, cause);
    }
}
