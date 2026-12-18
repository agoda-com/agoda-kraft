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
import org.jetbrains.kotlin.builtins.KotlinBuiltIns
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.descriptors.ClassDescriptor
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.descriptors.PropertyDescriptor
import org.jetbrains.kotlin.descriptors.annotations.AnnotationDescriptor
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtAnnotated
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassLiteralExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtLiteralStringTemplateEntry
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPostfixExpression
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.resolve.BindingContext
import org.jetbrains.kotlin.resolve.DescriptorToSourceUtils
import org.jetbrains.kotlin.resolve.calls.util.getResolvedCall
import org.jetbrains.kotlin.resolve.descriptorUtil.fqNameSafe
import org.jetbrains.kotlin.resolve.scopes.DescriptorKindFilter
import org.jetbrains.kotlin.resolve.scopes.MemberScope
import org.jetbrains.kotlin.types.AbbreviatedType
import org.jetbrains.kotlin.types.FlexibleType
import org.jetbrains.kotlin.types.KotlinType
import org.jetbrains.kotlin.types.TypeUtils
import org.jetbrains.kotlin.types.typeUtil.makeNotNullable

private const val GUIDE = "AG024"

private const val UNBOUNDED_COLLECTION =
    "Property '%s' is an unbounded %s on a request, so one call can send a huge collection and force the server to process all of it."
private const val SPRING_COLLECTION_ADVICE =
    "Add @Size(max = …) from jakarta.validation.constraints or javax.validation.constraints and enable request validation."
private const val KTOR_COLLECTION_ADVICE =
    "Configure Ktor request validation to reject oversized collections; @Size is not enforced by receive alone."

private const val UNBOUNDED_DATE_RANGE =
    "Properties '%s' and '%s' are an unbounded date range on a request, so one call can ask for an arbitrarily long span. Add a span annotation, a constraint on the type, or compare the two properties."

/**
 * Flags unbounded collections and date ranges on types received as a Ktor or Spring request body.
 *
 * Requires type resolution. The guide documents which bounds count and which are invisible.
 */
@RequiresTypeResolution
class BoundedRequestValues(config: Config) : Rule(config) {
    override val issue = Issue(
        javaClass.simpleName,
        Severity.Warning,
        "An unbounded collection or date range on a request can force the server to do unbounded work. Validate the item count and date span before processing the request.".withRuleGuide(GUIDE),
        Debt.FIVE_MINS,
    )

    @Configuration("Comma-separated simple names of annotations that bound a date range, matched on the request type, the type that declares the pair, or either property.")
    private val maxSpanAnnotationNames: String by config("MaxDateSpan")

    override fun visitKtFile(file: KtFile) {
        if (bindingContext == BindingContext.EMPTY) return
        val reported = mutableSetOf<String>()
        for (binding in file.requestBindings()) {
            val root = binding.type.classDescriptor() ?: continue
            inspect(
                classDescriptor = root,
                depth = 0,
                prefix = "",
                root = root,
                files = spanFiles(file, root),
                fallback = binding.site,
                reported = reported,
                seen = mutableMapOf(),
            )
        }
    }

    private fun inspect(
        classDescriptor: ClassDescriptor,
        depth: Int,
        prefix: String,
        root: ClassDescriptor,
        files: List<KtFile>,
        fallback: PsiElement,
        reported: MutableSet<String>,
        seen: MutableMap<String, Int>,
    ) {
        if (depth > MAX_DEPTH || classDescriptor.name.isSpecial) return
        val qualifiedName = classDescriptor.fqNameSafe.asString()
        val seenAt = seen[qualifiedName]
        if (seenAt != null && seenAt <= depth) return
        seen[qualifiedName] = depth

        val properties = classDescriptor.publicProperties()
        val isKtorReceive = fallback is KtCallExpression
        reportDatePairs(classDescriptor, properties, prefix, root, files, fallback, reported)
        for (property in properties) {
            val path = qualify(prefix, property.name.asString())
            val type = property.type
            if (type.isCollectionOrArray()) {
                if (isKtorReceive || !property.hasSizeMax()) {
                    val advice = if (isKtorReceive) KTOR_COLLECTION_ADVICE else SPRING_COLLECTION_ADVICE
                    val problem = UNBOUNDED_COLLECTION.format(path, type.collectionLabel())
                    reportOnce(reported, property.anchor(fallback), "$problem $advice".withRuleGuide(GUIDE))
                }
                continue
            }
            if (type.isSupportedDate() || depth == MAX_DEPTH) continue
            val nested = type.classDescriptor() ?: continue
            if (!nested.isWalkable()) continue
            inspect(nested, depth + 1, path, root, files, fallback, reported, seen)
        }
    }

    private fun reportDatePairs(
        declaring: ClassDescriptor,
        properties: List<PropertyDescriptor>,
        prefix: String,
        root: ClassDescriptor,
        files: List<KtFile>,
        fallback: PsiElement,
        reported: MutableSet<String>,
    ) {
        val dates = properties.filter { it.type.isSupportedDate() }
        for ((start, end) in datePairs(dates)) {
            if (hasSpanBound(declaring, root, start, end, files)) continue
            val message = UNBOUNDED_DATE_RANGE.format(
                qualify(prefix, start.name.asString()),
                qualify(prefix, end.name.asString()),
            )
            reportOnce(reported, start.anchor(fallback), message.withRuleGuide(GUIDE))
        }
    }

    /**
     * A span bound is searched on the type that declares the pair and on the outermost request type.
     * Validator and comparing-function bodies are read from the file that receives the request and
     * from the file that declares the request type. A check that lives only in some other file is invisible.
     */
    private fun hasSpanBound(
        declaring: ClassDescriptor,
        root: ClassDescriptor,
        start: PropertyDescriptor,
        end: PropertyDescriptor,
        files: List<KtFile>,
    ): Boolean {
        val names = spanAnnotationNames()
        val present = declaring.annotationSimpleNames() +
            root.annotationSimpleNames() +
            start.annotationSimpleNames() +
            end.annotationSimpleNames()
        if (present.any { it in names }) return true
        if (declaring.hasConstraintAnnotation() || root.hasConstraintAnnotation()) return true
        val targets = setOf(declaring, root)
        val startName = start.name.asString()
        val endName = end.name.asString()
        if (files.any { it.validatorBounds(targets, startName, endName) }) return true
        return files.any { it.functionBounds(targets, start, end) }
    }

    private fun spanAnnotationNames(): Set<String> =
        maxSpanAnnotationNames.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    private fun KtFile.requestBindings(): List<RequestBinding> {
        val bindings = mutableListOf<RequestBinding>()
        collectDescendantsOfType<KtCallExpression>().forEach { call ->
            val callee = call.calleeExpression?.text ?: return@forEach
            if (callee != "receive" && callee != "receiveNullable") return@forEach
            val descriptor = call.getResolvedCall(bindingContext)?.resultingDescriptor ?: return@forEach
            val fqName = descriptor.fqNameSafe.asString()
            val name = descriptor.name.asString()
            if (!fqName.startsWith("io.ktor.") || (name != "receive" && name != "receiveNullable")) return@forEach
            val typeReference = call.typeArguments.singleOrNull()?.typeReference ?: return@forEach
            val type = bindingContext[BindingContext.TYPE, typeReference] ?: return@forEach
            bindings += RequestBinding(type, call)
        }
        collectDescendantsOfType<KtParameter>().forEach { parameter ->
            if (!parameter.isSpringRequest()) return@forEach
            val type = parameter.resolvedType() ?: return@forEach
            bindings += RequestBinding(type, parameter)
        }
        return bindings
    }

    private fun KtParameter.isSpringRequest(): Boolean =
        annotationEntries.any { entry ->
            val fqName = bindingContext[BindingContext.ANNOTATION, entry]?.fqName?.asString()
            fqName == REQUEST_BODY || fqName == MODEL_ATTRIBUTE
        }

    private fun KtParameter.resolvedType(): KotlinType? =
        typeReference?.let { bindingContext[BindingContext.TYPE, it] }
            ?: bindingContext[BindingContext.VALUE_PARAMETER, this]?.type

    private fun KtFile.validatorBounds(targets: Set<ClassDescriptor>, start: String, end: String): Boolean =
        collectDescendantsOfType<KtClassOrObject>().any { declaration ->
            val descriptor = bindingContext[BindingContext.CLASS, declaration] ?: return@any false
            if (!descriptor.implementsValidator()) return@any false
            val validate = declaration.body?.functions?.firstOrNull { it.name == "validate" } ?: return@any false
            targets.any { validate.referencesClass(it) } && validate.mentionsNames(start, end)
        }

    private fun KtFile.functionBounds(targets: Set<ClassDescriptor>, start: PropertyDescriptor, end: PropertyDescriptor): Boolean =
        collectDescendantsOfType<KtFunction>().any { function ->
            function.takesAny(targets) && function.compares(start, end)
        }

    private fun KtFunction.takesAny(targets: Set<ClassDescriptor>): Boolean {
        if (receiverTypeReference.resolvesToAny(targets)) return true
        if (valueParameters.any { it.resolvedType().belongsToAny(targets) }) return true
        val named = this as? KtNamedFunction ?: return false
        val owner = bindingContext[BindingContext.FUNCTION, named]?.containingDeclaration as? ClassDescriptor
        return owner != null && targets.any { owner.sameClass(it) }
    }

    private fun KtTypeReference?.resolvesToAny(targets: Set<ClassDescriptor>): Boolean =
        this?.let { bindingContext[BindingContext.TYPE, it] }.belongsToAny(targets)

    private fun KtFunction.compares(start: PropertyDescriptor, end: PropertyDescriptor): Boolean {
        val body = bodyExpression ?: return false
        val binaries = listOfNotNull(body as? KtBinaryExpression) + body.collectDescendantsOfType<KtBinaryExpression>()
        if (binaries.any { it.compares(start, end) }) return true
        val calls = listOfNotNull(body as? KtCallExpression) + body.collectDescendantsOfType<KtCallExpression>()
        return calls.any { it.compares(start, end) }
    }

    private fun KtBinaryExpression.compares(start: PropertyDescriptor, end: PropertyDescriptor): Boolean {
        if (operationToken !in SPAN_OPERATORS) return false
        val leftExpression = left ?: return false
        val rightExpression = right ?: return false
        return (leftExpression.references(start) && rightExpression.references(end)) ||
            (leftExpression.references(end) && rightExpression.references(start))
    }

    private fun KtCallExpression.compares(start: PropertyDescriptor, end: PropertyDescriptor): Boolean {
        val descriptor = getResolvedCall(bindingContext)?.resultingDescriptor ?: return false
        val name = descriptor.name.asString()
        val fqName = descriptor.fqNameSafe.asString()
        val arguments = valueArguments.mapNotNull { it.getArgumentExpression() }
        return when {
            name == "compareTo" || name == "minus" -> {
                val receiver = explicitReceiver() ?: return false
                val argument = arguments.firstOrNull() ?: return false
                (receiver.references(start) && argument.references(end)) ||
                    (receiver.references(end) && argument.references(start))
            }
            name == "between" && fqName in BETWEEN_CALLS -> {
                if (arguments.size < 2) return false
                (arguments[0].references(start) && arguments[1].references(end)) ||
                    (arguments[0].references(end) && arguments[1].references(start))
            }
            else -> false
        }
    }

    private fun KtCallExpression.explicitReceiver(): KtExpression? {
        val qualified = parent as? KtQualifiedExpression ?: return null
        if (qualified.selectorExpression != this) return null
        return qualified.receiverExpression
    }

    private fun KtExpression.references(property: PropertyDescriptor): Boolean {
        val expression = unwrapReference(this)
        val references = mutableListOf<KtNameReferenceExpression>()
        if (expression is KtNameReferenceExpression) references += expression
        expression.collectDescendantsOfType<KtNameReferenceExpression>().forEach { references += it }
        return references.any { reference ->
            val target = bindingContext[BindingContext.REFERENCE_TARGET, reference] as? PropertyDescriptor
            target != null && target.matches(property)
        }
    }

    private fun unwrapReference(expression: KtExpression): KtExpression {
        var current = KtPsiUtil.deparenthesize(expression) ?: expression
        while (current is KtPostfixExpression && current.operationToken == KtTokens.EXCLEXCL) {
            current = KtPsiUtil.deparenthesize(current.baseExpression ?: return current) ?: return current
        }
        return current
    }

    private fun PsiElement.referencesClass(target: ClassDescriptor): Boolean {
        if (collectDescendantsOfType<KtTypeReference>().any { reference ->
            bindingContext[BindingContext.TYPE, reference].belongsTo(target)
        }
        ) {
            return true
        }
        return collectDescendantsOfType<KtClassLiteralExpression>().any { literal ->
            val receiver = literal.receiverExpression as? KtNameReferenceExpression ?: return@any false
            val descriptor = bindingContext[BindingContext.REFERENCE_TARGET, receiver] as? ClassDescriptor
            descriptor != null && descriptor.sameClass(target)
        }
    }

    private fun PsiElement.mentionsNames(start: String, end: String): Boolean {
        val names = mutableSetOf<String>()
        collectDescendantsOfType<KtNameReferenceExpression>().forEach { names += it.getReferencedName() }
        collectDescendantsOfType<KtStringTemplateExpression>().forEach { template ->
            template.plainLiteral()?.let { names += it }
        }
        return start in names && end in names
    }

    private fun ClassDescriptor.implementsValidator(): Boolean {
        if (fqNameSafe.asString() == VALIDATOR_FQ) return false
        val seen = mutableSetOf<String>()
        val pending = ArrayDeque<ClassDescriptor>()
        fun enqueue(type: KotlinType) {
            val descriptor = type.constructor.declarationDescriptor as? ClassDescriptor ?: return
            if (seen.add(descriptor.fqNameSafe.asString())) pending.add(descriptor)
        }
        typeConstructor.supertypes.forEach(::enqueue)
        while (pending.isNotEmpty()) {
            val current = pending.removeFirst()
            if (current.fqNameSafe.asString() == VALIDATOR_FQ) return true
            current.typeConstructor.supertypes.forEach(::enqueue)
        }
        return false
    }

    private fun ClassDescriptor.hasConstraintAnnotation(): Boolean {
        if (annotations.any { it.isMetaConstraint() }) return true
        val annotated = DescriptorToSourceUtils.descriptorToDeclaration(this) as? KtAnnotated ?: return false
        return annotated.annotationEntries.any { entry ->
            bindingContext[BindingContext.ANNOTATION, entry].isMetaConstraint()
        }
    }

    private fun AnnotationDescriptor?.isMetaConstraint(): Boolean {
        val annotationClass = this?.type?.constructor?.declarationDescriptor as? ClassDescriptor ?: return false
        return annotationClass.annotations.any { it.fqName?.asString() in CONSTRAINT_META }
    }

    private fun ClassDescriptor.publicProperties(): List<PropertyDescriptor> =
        unsubstitutedMemberScope
            .getContributedDescriptors(DescriptorKindFilter.VARIABLES, MemberScope.ALL_NAME_FILTER)
            .filterIsInstance<PropertyDescriptor>()
            .filter { it.visibility == DescriptorVisibilities.PUBLIC && !it.name.isSpecial }
            .distinctBy { it.name.asString() }

    private fun ClassDescriptor.isWalkable(): Boolean {
        if (kind != ClassKind.CLASS && kind != ClassKind.OBJECT &&
            kind != ClassKind.INTERFACE && kind != ClassKind.ENUM_CLASS
        ) {
            return false
        }
        val pkg = fqNameSafe.parent().asString()
        if (pkg == "kotlin" || pkg.startsWith("kotlin.")) return false
        if (pkg == "java" || pkg.startsWith("java.")) return false
        if (pkg.startsWith("javax.") || pkg.startsWith("jakarta.")) return false
        if (pkg.startsWith("org.jetbrains.") || pkg.startsWith("io.ktor.") || pkg.startsWith("org.springframework.")) {
            return false
        }
        return true
    }

    private fun PropertyDescriptor.hasSizeMax(): Boolean =
        declarationSites().filterIsInstance<KtAnnotated>().any { annotated ->
            annotated.annotationEntries.any { it.isSizeWithMax() }
        }

    private fun KtAnnotationEntry.isSizeWithMax(): Boolean {
        val fqName = bindingContext[BindingContext.ANNOTATION, this]?.fqName?.asString() ?: return false
        if (fqName !in SIZE_ANNOTATIONS) return false
        return declaresMax()
    }

    private fun KtAnnotationEntry.declaresMax(): Boolean {
        val arguments = valueArguments
        if (arguments.isEmpty()) return false
        if (arguments.any { it.getArgumentName()?.asName?.asString() == "max" }) return true
        val parameters = annotationConstructorParameters() ?: return false
        var position = 0
        for (argument in arguments) {
            val named = argument.getArgumentName()?.asName?.asString()
            val name = named ?: parameters.getOrNull(position)?.name?.asString()
            if (named == null) position += 1
            if (name == "max") return true
        }
        return false
    }

    private fun KtAnnotationEntry.annotationConstructorParameters() =
        (
            bindingContext[BindingContext.ANNOTATION, this]
                ?.type
                ?.constructor
                ?.declarationDescriptor as? ClassDescriptor
            )
            ?.let { it.unsubstitutedPrimaryConstructor ?: it.constructors.firstOrNull() }
            ?.valueParameters

    private fun ClassDescriptor.annotationSimpleNames(): Set<String> {
        val fromDescriptor = annotations.mapNotNull { it.fqName?.shortName()?.asString() }
        val fromPsi = (DescriptorToSourceUtils.descriptorToDeclaration(this) as? KtAnnotated)
            ?.annotationEntries
            ?.mapNotNull { it.shortName?.asString() }
            .orEmpty()
        return (fromDescriptor + fromPsi).toSet()
    }

    private fun PropertyDescriptor.annotationSimpleNames(): Set<String> {
        val fromPsi = declarationSites().filterIsInstance<KtAnnotated>().flatMap { annotated ->
            annotated.annotationEntries.mapNotNull { it.shortName?.asString() }
        }
        val fromDescriptor = annotations.mapNotNull { it.fqName?.shortName()?.asString() }
        return (fromPsi + fromDescriptor).toSet()
    }

    private fun PropertyDescriptor.declarationSites(): List<PsiElement> =
        listOfNotNull(DescriptorToSourceUtils.descriptorToDeclaration(this)) +
            overriddenDescriptors.mapNotNull { DescriptorToSourceUtils.descriptorToDeclaration(it) }

    private fun PropertyDescriptor.anchor(fallback: PsiElement): PsiElement {
        val declaration = declarationSites().firstOrNull()
        return (declaration as? KtNamedDeclaration)?.nameIdentifier ?: declaration ?: fallback
    }

    private fun PropertyDescriptor.matches(other: PropertyDescriptor): Boolean =
        identity().intersect(other.identity()).isNotEmpty()

    private fun PropertyDescriptor.identity(): Set<String> {
        val ids = linkedSetOf<String>()
        fun add(property: PropertyDescriptor) {
            val owner = property.containingDeclaration as? ClassDescriptor ?: return
            if (owner.name.isSpecial) return
            ids += owner.fqNameSafe.asString() + "." + property.name.asString()
        }
        add(this)
        overriddenDescriptors.forEach(::add)
        return ids
    }

    private fun KotlinType.isCollectionOrArray(): Boolean {
        val type = normalizedType()
        if (KotlinBuiltIns.isArrayOrPrimitiveArray(type)) return true
        val names = linkedSetOf<String>()
        type.constructor.declarationDescriptor?.fqNameSafe?.asString()?.let { names += it }
        TypeUtils.getAllSupertypes(type).forEach { supertype ->
            supertype.constructor.declarationDescriptor?.fqNameSafe?.asString()?.let { names += it }
        }
        return names.any { it in COLLECTION_TYPES }
    }

    private fun KotlinType.isSupportedDate(): Boolean =
        normalizedType().constructor.declarationDescriptor?.fqNameSafe?.asString() in DATE_TYPES

    private fun KotlinType.collectionLabel(): String =
        normalizedType().constructor.declarationDescriptor?.name?.asString() ?: "Collection"

    private fun KotlinType.classDescriptor(): ClassDescriptor? =
        (normalizedType().constructor.declarationDescriptor as? ClassDescriptor)
            ?.takeUnless { it.name.isSpecial }

    private fun KotlinType?.belongsTo(target: ClassDescriptor): Boolean {
        val descriptor = this?.classDescriptor() ?: return false
        return descriptor.sameClass(target)
    }

    private fun KotlinType?.belongsToAny(targets: Set<ClassDescriptor>): Boolean =
        targets.any { belongsTo(it) }

    private fun ClassDescriptor.sameClass(other: ClassDescriptor): Boolean =
        !name.isSpecial && !other.name.isSpecial && fqNameSafe == other.fqNameSafe

    private fun reportOnce(reported: MutableSet<String>, element: PsiElement, message: String) {
        val fileName = element.containingFile?.name ?: ""
        val key = "$fileName:${element.textRange.startOffset}:$message"
        if (!reported.add(key)) return
        report(CodeSmell(issue, Entity.from(element), message))
    }

    private data class RequestBinding(val type: KotlinType, val site: PsiElement)

    private companion object {
        const val MAX_DEPTH = 3
        const val REQUEST_BODY = "org.springframework.web.bind.annotation.RequestBody"
        const val MODEL_ATTRIBUTE = "org.springframework.web.bind.annotation.ModelAttribute"
        const val VALIDATOR_FQ = "org.springframework.validation.Validator"
        val SIZE_ANNOTATIONS = setOf(
            "jakarta.validation.constraints.Size",
            "javax.validation.constraints.Size",
        )
        val CONSTRAINT_META = setOf(
            "jakarta.validation.Constraint",
            "javax.validation.Constraint",
        )
        val COLLECTION_TYPES = setOf(
            "kotlin.collections.Collection",
            "kotlin.collections.MutableCollection",
            "kotlin.collections.List",
            "kotlin.collections.MutableList",
            "kotlin.collections.Set",
            "kotlin.collections.MutableSet",
            "java.util.Collection",
            "java.util.List",
            "java.util.Set",
        )
        val DATE_TYPES = setOf(
            "java.time.LocalDate",
            "java.time.LocalDateTime",
            "java.time.Instant",
            "java.time.OffsetDateTime",
        )
        val BETWEEN_CALLS = setOf(
            "java.time.Duration.between",
            "java.time.temporal.ChronoUnit.between",
            "java.time.temporal.TemporalUnit.between",
        )
        val SPAN_OPERATORS = setOf(KtTokens.LT, KtTokens.GT, KtTokens.LTEQ, KtTokens.GTEQ, KtTokens.MINUS)
    }
}

private fun spanFiles(current: KtFile, root: ClassDescriptor): List<KtFile> {
    val files = mutableListOf(current)
    val other = DescriptorToSourceUtils.getContainingFile(root)
    if (other != null && other != current) files += other
    return files
}

private fun datePairs(properties: List<PropertyDescriptor>): List<Pair<PropertyDescriptor, PropertyDescriptor>> {
    val byName = properties.associateBy { it.name.asString() }
    val pairs = mutableListOf<Pair<PropertyDescriptor, PropertyDescriptor>>()
    fun exact(start: String, end: String) {
        val from = byName[start] ?: return
        val to = byName[end] ?: return
        pairs += from to to
    }
    exact("from", "to")
    exact("start", "end")
    val used = pairs.flatMap { listOf(it.first.name.asString(), it.second.name.asString()) }.toMutableSet()
    properties.filter { it.name.asString().endsWith("From") && it.name.asString() !in used }.forEach { start ->
        val prefix = start.name.asString().removeSuffix("From")
        val end = byName[prefix + "To"] ?: return@forEach
        if (end.name.asString() in used) return@forEach
        pairs += start to end
        used += start.name.asString()
        used += end.name.asString()
    }
    return pairs
}

private fun qualify(prefix: String, name: String): String = if (prefix.isEmpty()) name else "$prefix.$name"

private fun KtStringTemplateExpression.plainLiteral(): String? {
    if (hasInterpolation()) return null
    val entry = entries.singleOrNull() as? KtLiteralStringTemplateEntry ?: return null
    return entry.text
}

private fun KotlinType.normalizedType(): KotlinType {
    var current = makeNotNullable()
    repeat(4) {
        when (val unwrapped = current.unwrap()) {
            is FlexibleType -> current = unwrapped.upperBound.makeNotNullable()
            is AbbreviatedType -> current = unwrapped.expandedType.makeNotNullable()
            else -> return TypeUtils.makeNotNullable(unwrapped)
        }
    }
    return current.makeNotNullable()
}
