package com.ims.accounting.application;

import com.ims.accounting.domain.model.AccountingSettings;
import com.ims.accounting.domain.model.MoneyAccount;
import com.ims.accounting.infrastructure.persistence.AccountingSettingsRepository;
import com.ims.accounting.infrastructure.persistence.MoneyAccountRepository;
import com.ims.accounting.spi.MoneyAccountPort;
import com.ims.shared.exception.ValidationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
public class MoneyAccountService implements MoneyAccountPort {

    private final AccountingSettingsRepository settingsRepository;
    private final MoneyAccountRepository moneyAccountRepository;

    public MoneyAccountService(AccountingSettingsRepository settingsRepository, MoneyAccountRepository moneyAccountRepository) {
        this.settingsRepository = settingsRepository;
        this.moneyAccountRepository = moneyAccountRepository;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void check(UUID moneyAccountId, boolean movesMoney) {
        if (moneyAccountId == null) {
            if (movesMoney && settingsRepository.findForPosting().filter(AccountingSettings::isStarted).isPresent()) {
                throw new ValidationException("moneyAccountId is required: select the cash or bank account");
            }
            return;
        }
        if (!movesMoney) {
            throw new ValidationException("moneyAccountId does not apply when credit or an advance is used");
        }
        if (moneyAccountRepository.findById(moneyAccountId).filter(MoneyAccount::isActive).isEmpty()) {
            throw new ValidationException("The selected cash or bank account does not exist or is not active");
        }
    }
}
