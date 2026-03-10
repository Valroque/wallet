package com.wallet.architecture;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;

import java.util.Set;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

@AnalyzeClasses(packages = "com.wallet", importOptions = ImportOption.DoNotIncludeTests.class)
public class ArchitectureTest {

    // ==================== Layer Enforcement ====================

    // Handlers must not access repositories directly.
    @ArchTest
    static final ArchRule handlers_must_not_depend_on_repositories =
            noClasses().that().resideInAPackage("..handler..")
                    .should().dependOnClassesThat().resideInAPackage("..repository..");

    // Handlers must not hold Pool references (service layer bypass).
    @ArchTest
    static final ArchRule handlers_must_not_depend_on_pool =
            noClasses().that().resideInAPackage("..handler..")
                    .should().dependOnClassesThat().haveFullyQualifiedName("io.vertx.rxjava3.sqlclient.Pool");

    // Services must not depend on Vert.x Web (no RoutingContext leakage).
    @ArchTest
    static final ArchRule services_must_not_depend_on_web =
            noClasses().that().resideInAPackage("..service..")
                    .should().dependOnClassesThat().resideInAnyPackage("io.vertx.rxjava3.ext.web..");

    // Services must not depend on Vert.x SQL client or Postgres driver (DIP: only ports).
    @ArchTest
    static final ArchRule services_must_not_depend_on_sql_client =
            noClasses().that().resideInAPackage("..service..")
                    .should().dependOnClassesThat().resideInAnyPackage(
                            "io.vertx.rxjava3.sqlclient..",
                            "io.vertx.sqlclient..",
                            "io.vertx.rxjava3.pgclient..",
                            "io.vertx.pgclient.."
                    );

    // Services must not depend on concrete repository implementations.
    @ArchTest
    static final ArchRule services_must_not_depend_on_repo_impls =
            noClasses().that().resideInAPackage("..service..")
                    .should().dependOnClassesThat()
                    .resideInAPackage("com.wallet.repository");

    // Repository ports must not depend on infrastructure.
    @ArchTest
    static final ArchRule ports_must_not_depend_on_infrastructure =
            noClasses().that().resideInAPackage("..repository.port..")
                    .should().dependOnClassesThat().resideInAnyPackage(
                            "io.vertx.rxjava3.sqlclient..",
                            "io.vertx.sqlclient..",
                            "io.vertx.rxjava3.pgclient.."
                    );

    // Repositories must not depend on the service layer (no circular deps).
    @ArchTest
    static final ArchRule repositories_must_not_depend_on_services =
            noClasses().that().resideInAPackage("..repository..")
                    .should().dependOnClassesThat().resideInAPackage("..service..");

    // Models must not depend on handler, service, or repository.
    @ArchTest
    static final ArchRule models_must_not_depend_on_upper_layers =
            noClasses().that().resideInAPackage("..model..")
                    .should().dependOnClassesThat()
                    .resideInAnyPackage("..handler..", "..service..", "..repository..");

    // Models must not depend on Vert.x SQL client (fromRow must live in repo impls).
    @ArchTest
    static final ArchRule models_must_not_depend_on_sqlclient =
            noClasses().that().resideInAPackage("..model..")
                    .should().dependOnClassesThat()
                    .resideInAnyPackage("io.vertx.sqlclient..", "io.vertx.rxjava3.sqlclient..");

    // ==================== Financial Safety ====================

    // No Float/Double for monetary values anywhere in the codebase.
    @ArchTest
    static final ArchRule no_floating_point_money =
            noClasses().that().resideInAPackage("com.wallet..")
                    .should().dependOnClassesThat()
                    .haveFullyQualifiedName("java.lang.Double")
            .orShould().dependOnClassesThat()
                    .haveFullyQualifiedName("java.lang.Float");

    // No BigDecimal: prevents mixing money representations (we use long for all amounts).
    @ArchTest
    static final ArchRule no_big_decimal_money =
            noClasses().that().resideInAPackage("com.wallet..")
                    .should().dependOnClassesThat()
                    .haveFullyQualifiedName("java.math.BigDecimal");

    // ==================== Anti-Tampering ====================

    // No System.out / System.err: all output must go through the logging framework.
    @ArchTest
    static final ArchRule no_stdout_stderr =
            noClasses().that().resideInAPackage("com.wallet..")
                    .and().doNotHaveSimpleName("MainVerticle")
                    .should().dependOnClassesThat()
                    .haveFullyQualifiedName("java.io.PrintStream");

    // Handlers must not depend on PgException (Postgres details must not leak to HTTP layer).
    @ArchTest
    static final ArchRule handlers_must_not_depend_on_pg_exception =
            noClasses().that().resideInAPackage("..handler..")
                    .should().dependOnClassesThat()
                    .resideInAnyPackage("io.vertx.pgclient..", "io.vertx.rxjava3.pgclient..");

    // Error package must not depend on any application layer (keep ErrorCode/WalletException standalone).
    @ArchTest
    static final ArchRule errors_must_not_depend_on_layers =
            noClasses().that().resideInAPackage("..error..")
                    .should().dependOnClassesThat()
                    .resideInAnyPackage("..handler..", "..service..", "..repository..", "..model..");
}
