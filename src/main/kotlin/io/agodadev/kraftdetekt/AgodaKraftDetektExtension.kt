package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.api.RuleSet
import io.gitlab.arturbosch.detekt.api.RuleSetProvider

class AgodaKraftDetektExtension : RuleSetProvider {
    override val ruleSetId: String = "agoda-kraft"

    override fun instance(config: Config): RuleSet {
        return RuleSet(
            ruleSetId,
            listOf(
                IgnoredReturnValueRule(config),
                ManualExceptionAssertion(config),
                RedundantTypeQualification(config),
                LogCaughtExceptionWithCause(config),
                NoTupleReturnInPublicApi(config),
                WeakCollectionAssertion(config),
                InterpolatedLogMessage(config),
                ManualSemaphoreHandling(config),
                DecimalToDoubleToString(config),
                WholeValueAssertion(config),
                LookupInLoop(config),
                RepositoryCallInLoop(config),
                ParallelMapForInMemoryWork(config),
                NullableCollectionType(config),
                TrivialForwardingHelper(config),
                RedundantReturnVariable(config),
                CommentedOutCode(config),
                HardcodedOperationalValue(config),
                RepeatedParameterGroup(config),
                PrivateFileLocalExtension(config),
                BoundedRequestValues(config),
                ConstantTimeSecretComparison(config),
                SecretsInLogs(config),
                SpoofableRequestHeaders(config),
                // Add other rules here when there is new ones
            )
        )
    }
}