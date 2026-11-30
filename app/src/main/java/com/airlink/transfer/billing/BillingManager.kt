package com.airlink.transfer.billing

import android.app.Activity
import android.content.Context
import com.airlink.transfer.model.ServerState
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class BillingManager(context: Context) : PurchasesUpdatedListener {

    private val _products = MutableStateFlow<List<ProductDetails>>(emptyList())
    val products: StateFlow<List<ProductDetails>> = _products.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val billingClient: BillingClient = BillingClient.newBuilder(context)
        .setListener(this)
        .enablePendingPurchases(
            PendingPurchasesParams.newBuilder()
                .enableOneTimeProducts()
                .enablePrepaidPlans()
                .build()
        )
        .build()

    fun startConnection() {
        billingClient.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    querySubscriptions()
                    queryActivePurchases()
                }
            }

            override fun onBillingServiceDisconnected() {
                // Will reconnect when user initiates purchase or app restarts
            }
        })
    }

    private fun querySubscriptions() {
        val productList = listOf(PRODUCT_MONTHLY, PRODUCT_YEARLY).map { id ->
            QueryProductDetailsParams.Product.newBuilder()
                .setProductId(id)
                .setProductType(BillingClient.ProductType.SUBS)
                .build()
        }
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(productList)
            .build()

        billingClient.queryProductDetailsAsync(params) { result, detailsList ->
            if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                _products.value = detailsList
            }
        }
    }

    private fun queryActivePurchases(notifyUser: Boolean = false) {
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.SUBS)
            .build()
        billingClient.queryPurchasesAsync(params) { result, purchases ->
            if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                val hasPro = purchases.any { it.purchaseState == Purchase.PurchaseState.PURCHASED }
                ServerState.setPro(hasPro)
                purchases.filter { !it.isAcknowledged }.forEach { acknowledge(it) }
                if (notifyUser) {
                    _statusMessage.value = if (hasPro) {
                        "Pro subscription restored from Google Play!"
                    } else {
                        "No active Pro subscription found on this Google Play account."
                    }
                }
            } else if (notifyUser) {
                _statusMessage.value = "Unable to query Google Play Billing (${result.responseCode})."
            }
        }
    }

    fun restorePurchases() {
        if (!billingClient.isReady) {
            _statusMessage.value = "Connecting to Google Play Billing..."
            startConnection()
            return
        }
        queryActivePurchases(notifyUser = true)
    }

    fun getFormattedPrice(productId: String, fallback: String): String {
        val details = _products.value.firstOrNull { it.productId == productId } ?: return fallback
        val phase = details.subscriptionOfferDetails
            ?.firstOrNull()
            ?.pricingPhases
            ?.pricingPhaseList
            ?.firstOrNull()
        return phase?.formattedPrice ?: fallback
    }

    fun launchPurchase(activity: Activity, productId: String) {
        val details = _products.value.firstOrNull { it.productId == productId }
        if (details == null) {
            _statusMessage.value =
                "Product '$productId' not found on Play Store yet. Create it in Play Console or test with Debug Pro toggle."
            return
        }
        val offerToken = details.subscriptionOfferDetails?.firstOrNull()?.offerToken ?: return
        val productParams = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(details)
            .setOfferToken(offerToken)
            .build()

        val flowParams = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(productParams))
            .build()

        billingClient.launchBillingFlow(activity, flowParams)
    }

    override fun onPurchasesUpdated(result: BillingResult, purchases: MutableList<Purchase>?) {
        when (result.responseCode) {
            BillingClient.BillingResponseCode.OK -> {
                purchases?.forEach { purchase ->
                    if (purchase.purchaseState == Purchase.PurchaseState.PURCHASED) {
                        ServerState.setPro(true)
                        if (!purchase.isAcknowledged) acknowledge(purchase)
                        _statusMessage.value = "AirLink Pro activated! Thank you."
                    }
                }
            }
            BillingClient.BillingResponseCode.USER_CANCELED -> {
                _statusMessage.value = "Purchase canceled."
            }
            else -> {
                _statusMessage.value = "Billing error (${result.responseCode}): ${result.debugMessage}"
            }
        }
    }

    private fun acknowledge(purchase: Purchase) {
        val params = AcknowledgePurchaseParams.newBuilder()
            .setPurchaseToken(purchase.purchaseToken)
            .build()
        billingClient.acknowledgePurchase(params) { }
    }

    fun endConnection() {
        billingClient.endConnection()
    }

    companion object {
        const val PRODUCT_MONTHLY = "airlink_pro_monthly"
        const val PRODUCT_YEARLY = "airlink_pro_yearly"
    }
}
