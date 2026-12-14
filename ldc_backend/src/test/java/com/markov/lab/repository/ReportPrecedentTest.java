package com.markov.lab.repository;

import com.markov.lab.entity.Account;
import com.markov.lab.entity.Equipment;
import com.markov.lab.entity.Period;
import com.markov.lab.entity.Report;
import com.markov.lab.entity.Status;
import com.markov.lab.entity.Structure;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * « Rapport précédent » d'une semaine : sert au stock initial de l'historique et de la saisie, et
 * aux règles de contrôle à la validation. Cas réel (INSP, COBAS 5800, rapport du 1er au 6 décembre) :
 * la semaine suivante étant déjà validée, l'historique prenait ses stocks pour stock initial.
 * Le précédent doit être le dernier rapport validé dont la semaine commence AVANT, quel que soit
 * l'ordre de création des rapports.
 */
@Testcontainers
@SpringBootTest
class ReportPrecedentTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired private ReportRepository reports;
    @Autowired private PeriodRepository periods;
    @Autowired private StatusRepository statuses;
    @Autowired private AccountRepository accounts;
    @Autowired private EquipmentRepository equipments;
    @Autowired private StructureRepository structures;

    private Account compte;
    private Structure structure;
    private String equipement;
    private Status valide;
    private Status brouillon;
    private Period s16nov, s23nov, s1dec, s7dec;
    private Report r23nov, r1dec, r7dec;

    @BeforeEach
    void semaines() {
        String suffixe = String.valueOf(System.nanoTime());
        valide = statuses.save(new Status(null, "APPROVED", null));
        brouillon = statuses.save(new Status(null, "DRAFT", null));
        structure = new Structure();
        structure.setName("INSP " + suffixe);
        structure = structures.save(structure);
        Equipment e = new Equipment();
        e.setName("COBAS 5800 " + suffixe);
        equipement = equipments.save(e).getName();
        compte = new Account();
        compte.setIsActive(true);
        compte = accounts.save(compte);
        compte.setStructures(new ArrayList<>(List.of(structure)));
        compte = accounts.save(compte);

        s16nov = semaine("SEM 16-AU-22 NOVEMBRE " + suffixe, LocalDate.of(2026, 11, 16));
        s23nov = semaine("SEM 23-AU-30 NOVEMBRE " + suffixe, LocalDate.of(2026, 11, 23));
        s1dec = semaine("SEM 01-AU-06 DÉCEMBRE " + suffixe, LocalDate.of(2026, 12, 1));
        s7dec = semaine("SEM 07-AU-13 DÉCEMBRE " + suffixe, LocalDate.of(2026, 12, 7));

        // Créés dans l'ordre des semaines, comme 7551, 7586, 7806 en production
        r23nov = rapport(s23nov, valide);
        r1dec = rapport(s1dec, valide);
        r7dec = rapport(s7dec, valide);
    }

    @Test
    void lHistoriqueDUneSemaineAncienneLitLaSemainePrecedenteEtPasLaSuivante() {
        List<Report> precedents = reports.findLastsValidReportByAccountAndEquipment(
                compte.getId(), equipement, valide.getId(), s1dec.getPeriodName());

        // L'écran garde le premier rapport qui n'est pas celui affiché
        Report retenu = precedents.stream().filter(r -> !r.getId().equals(r1dec.getId())).findFirst().orElseThrow();
        assertThat(retenu.getId()).isEqualTo(r23nov.getId());
        assertThat(precedents).extracting(Report::getId).doesNotContain(r7dec.getId(), r1dec.getId());
    }

    @Test
    void laSaisieEtLaValidationDUneSemaineLisentLaSemainePrecedente() {
        assertThat(reports.findLastValidReportByAccountAndEquipment(compte.getId(), equipement, valide.getId(), s1dec.getPeriodName()).getId())
                .isEqualTo(r23nov.getId());
        assertThat(reports.findLastValidReportByAccountAndEquipment(compte.getId(), equipement, valide.getId(), s7dec.getPeriodName()).getId())
                .isEqualTo(r1dec.getId());
        assertThat(reports.findLastValidReportByStructureAndEquipment(structure.getId(), equipement, valide.getId(), s1dec.getPeriodName()).getId())
                .isEqualTo(r23nov.getId());
    }

    @Test
    void laDateDeLaSemaineCompteEtNonLOrdreDeCreation() {
        // Une semaine plus ancienne validée après coup (identifiant plus grand)
        Report r16nov = rapport(s16nov, valide);
        assertThat(r16nov.getId()).isGreaterThan(r7dec.getId());

        assertThat(reports.findLastValidReportByAccountAndEquipment(compte.getId(), equipement, valide.getId(), s1dec.getPeriodName()).getId())
                .isEqualTo(r23nov.getId());
        assertThat(reports.findLastValidReportByAccountAndEquipment(compte.getId(), equipement, valide.getId(), s23nov.getPeriodName()).getId())
                .isEqualTo(r16nov.getId());
        // Sans semaine : le plus récent par date de semaine, pas le dernier créé
        assertThat(reports.findLastValidReportByAccountAndEquipment(compte.getId(), equipement, valide.getId(), "").getId())
                .isEqualTo(r7dec.getId());
    }

    @Test
    void unRapportNonValideNEstPasUnPrecedentEtLaPremiereSemaineNEnAPas() {
        rapport(s16nov, brouillon);
        assertThat(reports.findLastValidReportByAccountAndEquipment(compte.getId(), equipement, valide.getId(), s23nov.getPeriodName()))
                .isNull();
        assertThat(reports.findLastsValidReportByAccountAndEquipment(compte.getId(), equipement, valide.getId(), s23nov.getPeriodName()))
                .isEmpty();
    }

    private Period semaine(String nom, LocalDate debut) {
        Period p = new Period();
        p.setPeriodName(nom);
        p.setStartDate(debut);
        p.setEndDate(debut.plusDays(6));
        return periods.save(p);
    }

    private Report rapport(Period p, Status s) {
        Report r = new Report();
        r.setAccount(compte);
        r.setEquipment(equipments.findAll().stream().filter(e -> e.getName().equals(equipement)).findFirst().orElseThrow());
        r.setPeriod(p);
        r.setStatus(s);
        return reports.save(r);
    }
}
