package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.CodeSmell
import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.api.Debt
import io.gitlab.arturbosch.detekt.api.Entity
import io.gitlab.arturbosch.detekt.api.Issue
import io.gitlab.arturbosch.detekt.api.Rule
import io.gitlab.arturbosch.detekt.api.Severity
import io.gitlab.arturbosch.detekt.api.config
import io.gitlab.arturbosch.detekt.api.internal.Configuration
import io.gitlab.arturbosch.detekt.api.internal.RequiresTypeResolution
import org.jetbrains.kotlin.descriptors.DeclarationDescriptorWithVisibility
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.resolve.BindingContext
import org.jetbrains.kotlin.resolve.descriptorUtil.fqNameSafe

private const val PUBLIC_TUPLE_RETURN = "Public function '%s' returns %s, so callers must infer what each position means. Return a named type with descriptive properties, such as a data class."

@RequiresTypeResolution
class NoTupleReturnInPublicApi(config: Config) : Rule(config) {
    override val issue = Issue(
        javaClass.simpleName,
        Severity.Style,
        "AG005: This rule detects explicit Pair or Triple return types on public functions in configured API packages. see https://github.com/agoda-com/agoda-kraft/blob/main/doc/AG005.md",
        Debt.FIVE_MINS,
    )

    @Configuration("Package names to check, including their subpackages. An empty list checks nothing.")
    private val packages: List<String> by config(emptyList<String>())

    override fun visitNamedFunction(function: KtNamedFunction) {
        super.visitNamedFunction(function)
        val returnType = function.typeReference ?: return
        if (function.hasModifier(KtTokens.OVERRIDE_KEYWORD)) return
        val packageName = function.containingKtFile.packageFqName.asString()
        if (packages.none { it.isNotBlank() && (packageName == it || packageName.startsWith("$it.")) }) return

        val descriptor = bindingContext[BindingContext.FUNCTION, function] ?: return
        val isPublicApi = generateSequence(descriptor.containingDeclaration) { it.containingDeclaration }
            .filterIsInstance<DeclarationDescriptorWithVisibility>()
            .all { it.visibility == DescriptorVisibilities.PUBLIC && !it.name.isSpecial }
        if (descriptor.visibility != DescriptorVisibilities.PUBLIC || !isPublicApi) return

        val type = bindingContext[BindingContext.TYPE, returnType]?.constructor?.declarationDescriptor ?: return
        val typeName = type.fqNameSafe.asString()
        if (typeName != "kotlin.Pair" && typeName != "kotlin.Triple") return

        val message = PUBLIC_TUPLE_RETURN.format(function.name, type.name)
        report(CodeSmell(issue, Entity.from(returnType), message.withRuleGuide("AG005")))
    }
}
