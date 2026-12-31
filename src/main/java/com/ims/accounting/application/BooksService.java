package com.ims.accounting.application;

import com.ims.accounting.domain.model.AccountingSettings;
import com.ims.accounting.infrastructure.persistence.AccountingSettingsRepository;
import com.ims.accounting.spi.BooksPort;
import com.ims.shared.exception.BusinessRuleException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class BooksService implements BooksPort {

    private final AccountingSettingsRepository settingsRepository;

    public BooksService(AccountingSettingsRepository settingsRepository) {
        this.settingsRepository = settingsRepository;
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isStarted() {
        return settingsRepository.findAll().stream().anyMatch(AccountingSettings::isStarted);
    }

    /** The same with the shared lock of a posting, so the answer stays true until the calling transaction ends. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean isStartedForUpdate() {
        return settingsRepository.findForPosting().filter(AccountingSettings::isStarted).isPresent();
    }

    /** Takes the same shared lock as a posting, so the books cannot start until the calling transaction ends. */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireNotStarted(String message) {
        if (isStartedForUpdate()) {
            throw new BusinessRuleException(message);
        }
    }
}
