package com.fitmatch.service.support;

import com.fitmatch.config.PaymentProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

@Component @RequiredArgsConstructor
public class VietQrFactory {
    private final PaymentProperties properties;
    public String build(BigDecimal amount, String ref) {
        var bank = properties.getVietqr();
        String name = URLEncoder.encode(bank.getAccountName() == null ? "" : bank.getAccountName(), StandardCharsets.UTF_8);
        return "https://img.vietqr.io/image/" + bank.getBankBin() + "-" + bank.getAccountNo() + "-"
                + bank.getTemplate() + ".png?amount=" + amount.toBigIntegerExact() + "&addInfo=" + ref + "&accountName=" + name;
    }
}
