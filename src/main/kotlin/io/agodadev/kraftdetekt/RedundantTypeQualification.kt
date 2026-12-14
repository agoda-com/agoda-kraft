package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.CodeSmell
import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.api.Debt
import io.gitlab.arturbosch.detekt.api.Entity
import io.gitlab.arturbosch.detekt.api.Issue
import io.gitlab.arturbosch.detekt.api.Rule
import io.gitlab.arturbosch.detekt.api.Severity
import io.gitlab.arturbosch.detekt.api.internal.RequiresTypeResolution
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.descriptors.ClassifierDescriptor
import org.jetbrains.kotlin.descriptors.PackageViewDescriptor
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtParameterList
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtUserType
import org.jetbrains.kotlin.psi.psiUtil.getNonStrictParentOfType
import org.jetbrains.kotlin.resolve.BindingContext
import org.jetbrains.kotlin.resolve.descriptorUtil.fqNameSafe

private const val REDUNDANT_TYPE_QUALIFICATION = "This signature qualifies '%s' with its package even though the type is already imported. Use the short name to keep the signature readable without changing the type."

@RequiresTypeResolution
class RedundantTypeQualification(config: Config) : Rule(config) {
    override val issue = Issue(
        javaClass.simpleName,
        Severity.Style,
        "AG003: This rule detects package qualifiers on explicitly imported types in top-level signatures. see https://github.com/agoda-com/agoda-kraft/blob/main/doc/AG003.md",
        Debt.FIVE_MINS,
    )

    override fun visitUserType(type: KtUserType) {
        super.visitUserType(type)
        val qualifier = type.qualifier?.referenceExpression ?: return
        if (bindingContext[BindingContext.REFERENCE_TARGET, qualifier] !is PackageViewDescriptor) return
        val reference = type.referenceExpression ?: return
        val target = bindingContext[BindingContext.REFERENCE_TARGET, reference] as? ClassifierDescriptor ?: return
        if (!type.isInTopLevelSignature()) return

        val file = type.containingKtFile
        val shortName = reference.getReferencedNameAsName()
        val explicitImport = file.importDirectives.mapNotNull { it.importPath }
            .singleOrNull { !it.isAllUnder && it.importedName == shortName } ?: return
        if (explicitImport.hasAlias() || explicitImport.fqName != target.fqNameSafe) return

        val message = REDUNDANT_TYPE_QUALIFICATION.format(reference.text)
        report(CodeSmell(issue, Entity.from(type), message.withRuleGuide("AG003")))
    }

    // Detekt 1.x does not supply lexical scopes here. Restrict the check to signatures
    // where a matching explicit import cannot be shadowed by a local classifier.
    private fun KtUserType.isInTopLevelSignature(): Boolean {
        val typeReference = when (val owner = getNonStrictParentOfType<KtDeclaration>()) {
            is KtNamedFunction -> owner.typeReference.takeIf { owner.parent is KtFile && owner.typeParameters.isEmpty() }
            is KtProperty -> owner.typeReference.takeIf { owner.parent is KtFile && owner.typeParameters.isEmpty() }
            is KtParameter -> {
                val function = (owner.parent as? KtParameterList)?.parent as? KtNamedFunction
                owner.typeReference.takeIf { function?.parent is KtFile && function.typeParameters.isEmpty() }
            }
            else -> null
        }
        return typeReference != null && PsiTreeUtil.isAncestor(typeReference, this, true)
    }
}
